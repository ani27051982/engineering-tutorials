/**
 * Sender keys for groups (after the published Signal "Sender Keys" design,
 * simplified).
 *
 * Pairwise fan-out encrypts a group message once per recipient DEVICE: a
 * 256 member group with 1.5 devices each is ~384 encryptions and ~384
 * ciphertexts uploaded from a phone, per message. With sender keys, each
 * sender device makes a chain key and a signing key for the group, sends
 * them ONCE to every member device over the pairwise sessions (a sender key
 * distribution message, SKDM), and from then on encrypts each group
 * message ONCE; the server copies that one ciphertext to every member
 * device.
 *
 *   message key n   = HMAC(chain key n, 1); chain key n+1 = HMAC(chain key n, 2)
 *   each message is signed with the sender's group signing key, so a member
 *   (who also holds the chain key) cannot forge messages as someone else
 *
 * The cost: the chain only moves forward (forward secrecy within the chain)
 * but has no DH ratchet, so there is no break-in recovery until the key is
 * replaced. It MUST be replaced when a member (or a member's device) is
 * removed: every remaining member makes a new sender key and distributes it
 * to the remaining devices, otherwise the removed member, who still has the
 * old chain key, could read new messages from any ciphertext it obtains
 * (bug regressions: bug_removed_member_reads_new_group_messages_without_rotation
 * and, for a device, bug_unlinked_device_reads_new_group_messages).
 * @module senderkey
 *
 * Author: Animesh Kumar Dubey
 */

import { b64, DecryptError, ed25519, hmac, open, seal, sign, unb64, verify } from './crypto.js';

const MAX_FORWARD = 2_000;
const MAX_STORED_SKIPPED = 2_000;
const step = (ck) => [hmac(ck, Buffer.from([2])), hmac(ck, Buffer.from([1]))];
const ad = (groupId, keyId, n) => Buffer.from(`${groupId}|${keyId}|${n}`);

/** Our own sender key for one group. */
export class OwnSenderKey {
  /**
   * @param {string} groupId
   * @param {(n: number) => Buffer} rand
   */
  constructor(groupId, rand) {
    this.groupId = groupId;
    this.keyId = rand(4).toString('hex');
    this.chainKey = rand(32);
    this.n = 0;
    this.signing = ed25519(rand(32));
    this.distributedTo = new Set(); // device ids that have this key
  }

  /** What every member device must receive (pairwise encrypted). */
  distribution() {
    return { groupId: this.groupId, keyId: this.keyId, n: this.n, chainKey: b64(this.chainKey), signingKey: b64(this.signing.pub) };
  }

  /** @returns {{keyId: string, n: number, c: string, s: string}} */
  encrypt(plaintext) {
    let mk;
    const n = this.n++;
    [this.chainKey, mk] = step(this.chainKey);
    const c = seal(mk, plaintext, ad(this.groupId, this.keyId, n));
    return { keyId: this.keyId, n, c: b64(c), s: b64(sign(this.signing.priv, Buffer.concat([ad(this.groupId, this.keyId, n), c]))) };
  }
}

/** Another device's sender key, as received in its distribution message. */
export class PeerSenderKey {
  constructor(dist) {
    this.groupId = dist.groupId;
    this.keyId = dist.keyId;
    this.n = dist.n;
    this.chainKey = unb64(dist.chainKey);
    this.signingKey = unb64(dist.signingKey);
    this.skipped = new Map();
  }

  /** @returns {Buffer} plaintext */
  decrypt(msg) {
    if (msg.keyId !== this.keyId) throw new DecryptError('unknown sender key id');
    const c = unb64(msg.c);
    const a = ad(this.groupId, msg.keyId, msg.n);
    if (!verify(this.signingKey, Buffer.concat([a, c]), unb64(msg.s))) throw new DecryptError('bad sender signature');
    if (this.skipped.has(msg.n)) {
      const mk = this.skipped.get(msg.n);
      const pt = open(mk, c, a);
      this.skipped.delete(msg.n);
      return pt;
    }
    if (msg.n < this.n) throw new DecryptError('message key already used (duplicate or too old)');
    if (msg.n - this.n > MAX_FORWARD) throw new DecryptError('too far ahead');
    let ck = this.chainKey;
    const skipped = new Map();
    for (let i = this.n; i < msg.n; i++) {
      let mk;
      [ck, mk] = step(ck);
      skipped.set(i, mk);
    }
    let mk;
    [ck, mk] = step(ck);
    const pt = open(mk, c, a); // throws before any state changes
    for (const [i, k] of skipped) this.skipped.set(i, k);
    for (const i of this.skipped.keys()) {
      if (this.skipped.size <= MAX_STORED_SKIPPED) break;
      this.skipped.delete(i); // oldest first, so a member who keeps jumping ahead cannot fill our memory
    }
    this.chainKey = ck;
    this.n = msg.n + 1;
    return pt;
  }
}
