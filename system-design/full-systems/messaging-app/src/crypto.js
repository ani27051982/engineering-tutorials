/**
 * Crypto primitives, all from Node's built-in `node:crypto`:
 *
 *   X25519        Diffie-Hellman key agreement (identity, pre-keys, ratchet keys)
 *   Ed25519       signatures (signed pre-keys, signed device lists, sender keys)
 *   HKDF-SHA256   key derivation (X3DH output, root chain)
 *   HMAC-SHA256   symmetric chains (message keys)
 *   AES-256-GCM   authenticated encryption of every message and media blob
 *
 * THIS IS A TEACHING MODEL, NOT AUDITED CRYPTO. It follows the shape of the
 * published Signal specifications (X3DH, Double Ratchet, Sender Keys) closely
 * enough to show the properties and the costs, and leaves out what a real
 * implementation needs (XEdDSA so one key can both sign and agree, constant
 * time comparisons everywhere, key erasure from memory, protobuf framing,
 * header encryption, replay windows, formal review). Do not ship it.
 *
 * Keys can be made from 32 seed bytes, so a scenario that passes seeded
 * bytes gets the same key pairs, ciphertexts and safety numbers on every
 * run; the server and real clients pass `crypto.randomBytes`.
 * @module crypto
 *
 * Author: Animesh Kumar Dubey
 */

import crypto from 'node:crypto';

// DER prefixes: PKCS#8 private key and SPKI public key for each curve (RFC 8410).
const X_PRIV = Buffer.from('302e020100300506032b656e04220420', 'hex');
const X_PUB = Buffer.from('302a300506032b656e032100', 'hex');
const ED_PRIV = Buffer.from('302e020100300506032b657004220420', 'hex');
const ED_PUB = Buffer.from('302a300506032b6570032100', 'hex');

const rawPublic = (pub) => Buffer.from(pub.export({ format: 'der', type: 'spki' }).subarray(-32));

/**
 * @typedef {object} KeyPair
 * @property {crypto.KeyObject} priv
 * @property {Buffer} pub 32 raw bytes (what goes on the wire)
 */

/** @param {Buffer} seed 32 bytes @returns {KeyPair} an X25519 key pair */
export function x25519(seed) {
  const priv = crypto.createPrivateKey({ key: Buffer.concat([X_PRIV, seed]), format: 'der', type: 'pkcs8' });
  return { priv, pub: rawPublic(crypto.createPublicKey(priv)) };
}

/** @param {Buffer} seed 32 bytes @returns {KeyPair} an Ed25519 key pair */
export function ed25519(seed) {
  const priv = crypto.createPrivateKey({ key: Buffer.concat([ED_PRIV, seed]), format: 'der', type: 'pkcs8' });
  return { priv, pub: rawPublic(crypto.createPublicKey(priv)) };
}

/** X25519 shared secret between our private key and their 32 byte public key. */
export function dh(priv, theirPub) {
  const publicKey = crypto.createPublicKey({ key: Buffer.concat([X_PUB, theirPub]), format: 'der', type: 'spki' });
  return crypto.diffieHellman({ privateKey: priv, publicKey });
}

/**
 * Can this public key be used at all? 32 bytes, and not one of the few
 * points whose shared secret is always zero (node:crypto refuses those, so
 * a directory that served one would make every sender fail).
 * @returns {boolean}
 */
export function usableX25519(pub) {
  try {
    return pub.length === 32 && dh(PROBE.priv, pub).length === 32;
  } catch {
    return false;
  }
}

/** Ed25519 signature (deterministic). */
export function sign(priv, data) {
  return crypto.sign(null, data, priv);
}

/** @returns {boolean} */
export function verify(pub, data, signature) {
  try {
    const publicKey = crypto.createPublicKey({ key: Buffer.concat([ED_PUB, pub]), format: 'der', type: 'spki' });
    return crypto.verify(null, data, publicKey, signature);
  } catch {
    return false;
  }
}

/** HKDF-SHA256. */
export function hkdf(ikm, salt, info, length) {
  return Buffer.from(crypto.hkdfSync('sha256', ikm, salt, Buffer.from(info), length));
}

/** HMAC-SHA256. */
export function hmac(key, data) {
  return crypto.createHmac('sha256', key).update(data).digest();
}

/** SHA-256. */
export function sha256(data) {
  return crypto.createHash('sha256').update(data).digest();
}

/**
 * AES-256-GCM with a key and nonce derived from one 32 byte message key, so
 * each message key encrypts exactly one message and the nonce never repeats.
 * @returns {Buffer} ciphertext followed by the 16 byte tag
 */
export function seal(messageKey, plaintext, ad = Buffer.alloc(0)) {
  const okm = hkdf(messageKey, Buffer.alloc(32), 'msg-keys', 44);
  const c = crypto.createCipheriv('aes-256-gcm', okm.subarray(0, 32), okm.subarray(32, 44));
  c.setAAD(ad);
  return Buffer.concat([c.update(plaintext), c.final(), c.getAuthTag()]);
}

/**
 * Opens what `seal` made; throws `DecryptError` on a wrong key, a changed
 * byte or a changed associated data.
 * @returns {Buffer}
 */
export function open(messageKey, sealed, ad = Buffer.alloc(0)) {
  if (sealed.length < 16) throw new DecryptError('ciphertext too short');
  const okm = hkdf(messageKey, Buffer.alloc(32), 'msg-keys', 44);
  const d = crypto.createDecipheriv('aes-256-gcm', okm.subarray(0, 32), okm.subarray(32, 44));
  d.setAAD(ad);
  d.setAuthTag(sealed.subarray(sealed.length - 16));
  try {
    return Buffer.concat([d.update(sealed.subarray(0, sealed.length - 16)), d.final()]);
  } catch {
    throw new DecryptError('authentication failed (wrong key or tampered)');
  }
}

/** Thrown when a ciphertext does not open. */
export class DecryptError extends Error {
  constructor(message) {
    super(message);
    this.name = 'DecryptError';
  }
}

/** A throwaway key pair, only for `usableX25519`; it protects nothing. */
const PROBE = x25519(Buffer.alloc(32, 7));

/** Base64 helpers for JSON on the wire. */
export const b64 = (buf) => Buffer.from(buf).toString('base64');
export const unb64 = (s) => Buffer.from(String(s), 'base64');
