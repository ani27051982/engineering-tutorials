/**
 * Pairwise sessions: X3DH to agree a first secret with a device that may
 * be offline, then a simplified Double Ratchet for every message after.
 *
 * X3DH (after the published Signal specification, simplified). Bob's device
 * uploaded a bundle: identity key IKb, signed pre-key SPKb (signed by Bob's
 * device signing key), and a stock of one-time pre-keys OPKb. Alice's
 * device fetches a bundle (the server pops one OPKb), checks the signature,
 * makes an ephemeral key EKa and computes
 *
 *   DH1 = DH(IKa, SPKb)   DH2 = DH(EKa, IKb)   DH3 = DH(EKa, SPKb)   DH4 = DH(EKa, OPKb)
 *   SK  = HKDF(DH1 || DH2 || DH3 || DH4)
 *
 * Bob can compute the same SK later from the header of Alice's first
 * message (IKa, EKa, which pre-keys were used), with nobody online at the
 * same time. The one-time key is deleted after that first use.
 *
 * Double Ratchet (after the published specification, simplified):
 *
 *   symmetric ratchet   chain key CK -> (next CK, message key MK) by HMAC;
 *                       each MK encrypts ONE message and is then deleted
 *   DH ratchet          each time the conversation turns around, the
 *                       sender makes a new X25519 key pair; both sides mix
 *                       the new DH output into the root key, which starts
 *                       fresh chains
 *
 * What that buys:
 *   forward secrecy      keys of past messages are gone and chains only go
 *                        forward: stealing today's state does not decrypt
 *                        yesterday's messages
 *   break-in recovery    after the next DH step, a stolen state no longer
 *                        decrypts new messages (the thief lacks the new
 *                        private key)
 *   out of order         message keys of skipped messages are kept (up to
 *                        MAX_SKIP) so late arrivals still decrypt
 *
 * A failed decryption leaves the state unchanged (it works on a copy), and
 * a one-time pre-key is deleted only after the first message opened.
 * Teaching model, not audited crypto: no header encryption, no XEdDSA, no
 * memory erasure.
 * @module session
 *
 * Author: Animesh Kumar Dubey
 */

import { b64, DecryptError, dh, hkdf, hmac, open, seal, unb64, verify, x25519 } from './crypto.js';

export const MAX_SKIP = 1_000;
const MAX_STORED_SKIPPED = 2_000;

/**
 * Alice's side of X3DH.
 * @param {{dh: {priv: object, pub: Buffer}}} ours our device identity
 * @param {object} bundle {ik, sk, signedPreKey: {id, pub, sig}, oneTimePreKey: {id, pub}|null}
 * @param {(n: number) => Buffer} rand
 */
export function x3dhInitiate(ours, bundle, rand) {
  const spk = unb64(bundle.signedPreKey.pub);
  if (!verify(unb64(bundle.sk), spk, unb64(bundle.signedPreKey.sig))) throw new Error('signed pre-key signature does not verify');
  const ek = x25519(rand(32));
  const ikB = unb64(bundle.ik);
  const parts = [dh(ours.dh.priv, spk), dh(ek.priv, ikB), dh(ek.priv, spk)];
  if (bundle.oneTimePreKey) parts.push(dh(ek.priv, unb64(bundle.oneTimePreKey.pub)));
  const sk = hkdf(Buffer.concat([Buffer.alloc(32, 0xff), ...parts]), Buffer.alloc(32), 'X3DH-teaching', 32);
  return {
    sk,
    ad: Buffer.concat([ours.dh.pub, ikB]),
    remoteRatchetKey: spk,
    header: { ik: b64(ours.dh.pub), ek: b64(ek.pub), spkId: bundle.signedPreKey.id, opkId: bundle.oneTimePreKey?.id ?? null },
  };
}

/**
 * Bob's side of X3DH, from the first message's header. The one-time key is
 * only looked up here: the caller deletes it (`takeOneTime(opkId)`) once the
 * message really opened. Deleting it first would let anyone burn Bob's keys
 * with garbage that names their ids.
 * @param {{dh: {priv: object, pub: Buffer}}} ours
 * @param {import('./identity.js').PreKeys} prekeys
 * @param {{ik: string, ek: string, spkId: number, opkId: number|null}} header
 */
export function x3dhRespond(ours, prekeys, header) {
  const spk = prekeys.signed.get(header.spkId);
  if (!spk) throw new DecryptError('unknown signed pre-key');
  const ikA = unb64(header.ik);
  const ekA = unb64(header.ek);
  const parts = [dh(spk.kp.priv, ikA), dh(ours.dh.priv, ekA), dh(spk.kp.priv, ekA)];
  if (header.opkId !== null) {
    const opk = prekeys.oneTime.get(header.opkId);
    if (!opk) throw new DecryptError('one-time pre-key already used or unknown (replayed first message?)');
    parts.push(dh(opk.priv, ekA));
  }
  const sk = hkdf(Buffer.concat([Buffer.alloc(32, 0xff), ...parts]), Buffer.alloc(32), 'X3DH-teaching', 32);
  return { sk, ad: Buffer.concat([ikA, ours.dh.pub]), ratchetKey: spk.kp, opkId: header.opkId };
}

const kdfRoot = (rk, dhOut) => {
  const okm = hkdf(dhOut, rk, 'ratchet-root', 64);
  return [okm.subarray(0, 32), okm.subarray(32)];
};
const kdfChain = (ck) => [hmac(ck, Buffer.from([2])), hmac(ck, Buffer.from([1]))];
const headerBytes = (h) => Buffer.from(`${h.dh}|${h.pn}|${h.n}`);

/** One Double Ratchet session with one remote device. */
export class RatchetSession {
  /** @param {(n: number) => Buffer} rand */
  constructor(rand) {
    this.rand = rand;
    this.skipped = new Map();
    this.stats = { sent: 0, received: 0, dhSteps: 0, skippedUsed: 0 };
  }

  /** The initiator's state right after X3DH. */
  static initiator(sk, ad, remoteRatchetKey, rand) {
    const s = new RatchetSession(rand);
    s.ad = ad;
    s.DHs = x25519(rand(32));
    s.DHr = remoteRatchetKey;
    [s.RK, s.CKs] = kdfRoot(sk, dh(s.DHs.priv, s.DHr));
    s.CKr = null;
    s.Ns = 0;
    s.Nr = 0;
    s.PN = 0;
    return s;
  }

  /** The responder's state: its signed pre-key is the first ratchet key. */
  static responder(sk, ad, ratchetKey, rand) {
    const s = new RatchetSession(rand);
    s.ad = ad;
    s.DHs = ratchetKey;
    s.DHr = null;
    s.RK = sk;
    s.CKs = null;
    s.CKr = null;
    s.Ns = 0;
    s.Nr = 0;
    s.PN = 0;
    return s;
  }

  /**
   * @param {Buffer} plaintext
   * @param {string} [context] where the message belongs (the conversation id): authenticated, not sent,
   *   so a server that shows the ciphertext in another conversation makes it unreadable
   * @returns {{header: {dh: string, pn: number, n: number}, c: string}}
   */
  encrypt(plaintext, context = '') {
    let mk;
    [this.CKs, mk] = kdfChain(this.CKs);
    const header = { dh: b64(this.DHs.pub), pn: this.PN, n: this.Ns };
    this.Ns++;
    this.stats.sent++;
    return { header, c: b64(seal(mk, plaintext, this.#ad(header, context))) };
  }

  /**
   * @param {{dh: string, pn: number, n: number}} header
   * @param {string} c base64
   * @param {string} [context] what the sender gave to `encrypt`
   * @returns {Buffer} plaintext; throws DecryptError and keeps the state as it was
   */
  decrypt(header, c, context = '') {
    const snap = this.#snapshot();
    try {
      return this.#decrypt(header, unb64(c), context);
    } catch (err) {
      Object.assign(this, snap);
      throw err instanceof DecryptError ? err : new DecryptError(err.message);
    }
  }

  #ad(header, context) {
    return Buffer.concat([this.ad, headerBytes(header), Buffer.from(`|${context}`)]);
  }

  #decrypt(header, ct, context) {
    const ad = this.#ad(header, context);
    const sk = `${header.dh}|${header.n}`;
    if (this.skipped.has(sk)) {
      const mk = this.skipped.get(sk);
      const pt = open(mk, ct, ad);
      this.skipped.delete(sk);
      this.stats.skippedUsed++;
      this.stats.received++;
      return pt;
    }
    if (this.DHr === null || header.dh !== b64(this.DHr)) {
      this.#skip(header.pn);
      // DH ratchet step: their new key, then a new key of ours.
      this.PN = this.Ns;
      this.Ns = 0;
      this.Nr = 0;
      this.DHr = unb64(header.dh);
      [this.RK, this.CKr] = kdfRoot(this.RK, dh(this.DHs.priv, this.DHr));
      this.DHs = x25519(this.rand(32));
      [this.RK, this.CKs] = kdfRoot(this.RK, dh(this.DHs.priv, this.DHr));
      this.stats.dhSteps++;
    }
    this.#skip(header.n);
    let mk;
    [this.CKr, mk] = kdfChain(this.CKr);
    this.Nr++;
    const pt = open(mk, ct, ad);
    this.stats.received++;
    return pt;
  }

  #skip(until) {
    if (this.CKr === null) return;
    if (until - this.Nr > MAX_SKIP) throw new DecryptError('too many skipped messages');
    while (this.Nr < until) {
      let mk;
      [this.CKr, mk] = kdfChain(this.CKr);
      this.skipped.set(`${b64(this.DHr)}|${this.Nr}`, mk);
      this.Nr++;
      if (this.skipped.size > MAX_STORED_SKIPPED) this.skipped.delete(this.skipped.keys().next().value);
    }
  }

  #snapshot() {
    return { DHs: this.DHs, DHr: this.DHr, RK: this.RK, CKs: this.CKs, CKr: this.CKr, Ns: this.Ns, Nr: this.Nr, PN: this.PN, skipped: new Map(this.skipped), stats: { ...this.stats } };
  }

  /**
   * A copy of the whole state, as a thief who reads the phone's memory at
   * this moment would have it (tests only).
   * @returns {RatchetSession}
   */
  steal() {
    const s = new RatchetSession(this.rand);
    Object.assign(s, this.#snapshot(), { ad: this.ad, rand: () => Buffer.alloc(32, 0x42) });
    return s;
  }
}
