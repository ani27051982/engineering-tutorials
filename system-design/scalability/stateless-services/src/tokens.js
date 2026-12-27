/**
 * Signed session tokens (JWT-style, HS256): the session lives in the
 * token the client sends back, so any instance can check it without a
 * store lookup.
 *
 *   base64url({"alg":"HS256","typ":"JWT","kid":"k2"}) . base64url(claims) . base64url(HMAC-SHA256)
 *
 * - **Key rotation**: a `Keyring` holds one `active` key (signs) and any
 *   number of `verify` keys (still accepted). Rotating makes a new key
 *   active and the old one verify-only; the old key can be retired only
 *   after every token it signed has expired (one token lifetime), or those
 *   users are logged out early.
 * - **Revocation** is the price of not having a store: a token is valid
 *   until `exp` wherever it is checked. Logout and "log out everywhere"
 *   need a deny list of token ids (`jti`) kept until each token's `exp`
 *   plus the clock skew, which is a store lookup again (or a list pushed to
 *   every running instance and read once by every new one).
 * - The verifier accepts only HS256 with a known kid and compares the MAC
 *   in constant time (an `alg: none` token or a token signed with an
 *   unknown key is rejected).
 * @module tokens
 *
 * Author: Animesh Kumar Dubey
 */

import { createHash, createHmac, timingSafeEqual } from 'node:crypto';

const b64u = (buf) => Buffer.from(buf).toString('base64url');

/** Clock skew the verifier allows on `exp` and `iat` (seconds). */
export const SKEW_SEC = 30;
const enc = (obj) => b64u(JSON.stringify(obj));

/** A set of HMAC keys with one active signer. */
export class Keyring {
  /**
   * @param {{seed?: string, firstKid?: string}} [o] secrets are derived from the seed
   *   (deterministic for the tests; in production they come from a secret manager)
   */
  constructor({ seed = 'dev-secret', firstKid = 'k1' } = {}) {
    this.seed = seed;
    this.keys = new Map();
    this.n = 0;
    this.add(firstKid, 'active');
  }

  /** @param {string} kid @param {'active'|'verify'} state */
  add(kid, state = 'verify') {
    const secret = createHash('sha256').update(`${this.seed}:${kid}`).digest();
    if (state === 'active') for (const k of this.keys.values()) if (k.state === 'active') k.state = 'verify';
    this.keys.set(kid, { kid, secret, state });
    this.n++;
    return kid;
  }

  /** The key new tokens are signed with. */
  get active() {
    for (const k of this.keys.values()) if (k.state === 'active') return k;
    throw new Error('no active key');
  }

  /**
   * Makes a new key active; the old active key becomes verify-only.
   * @param {string} [kid]
   * @returns {string} the new kid
   */
  rotate(kid = `k${this.n + 1}`) {
    return this.add(kid, 'active');
  }

  /** Stops accepting a key: tokens it signed are rejected from now on. */
  retire(kid) {
    const k = this.keys.get(kid);
    if (!k) return;
    if (k.state === 'active') throw new Error('cannot retire the active key');
    k.state = 'retired';
  }

  /** Kids still accepted. */
  accepted() {
    return [...this.keys.values()].filter((k) => k.state !== 'retired').map((k) => k.kid);
  }
}

/**
 * What the shop puts in a session token, and nothing more: the size on
 * every request (tokenSize) is measured on exactly these claims.
 * @param {{user: string, jti: string, iatSec: number, lifetimeSec: number}} o
 */
export function sessionClaims({ user, jti, iatSec, lifetimeSec }) {
  return { sub: user, jti, iat: iatSec, exp: iatSec + lifetimeSec };
}

/**
 * @param {object} claims (sub, jti, iat, exp in seconds, anything else)
 * @param {Keyring} keyring
 * @returns {string}
 */
export function signToken(claims, keyring) {
  const k = keyring.active;
  const head = `${enc({ alg: 'HS256', typ: 'JWT', kid: k.kid })}.${enc(claims)}`;
  return `${head}.${b64u(createHmac('sha256', k.secret).update(head).digest())}`;
}

/**
 * Checks a token. `nowMs` is the caller's clock; `exp` and `iat` are in
 * seconds, as in JWT. A clock skew allowance applies to both.
 * @param {string} token
 * @param {Keyring} keyring
 * @param {number} nowMs
 * @param {{skewSec?: number}} [o]
 * @returns {{ok: true, claims: object, kid: string} | {ok: false, reason: string}}
 */
export function verifyToken(token, keyring, nowMs, { skewSec = SKEW_SEC } = {}) {
  if (typeof token !== 'string' || token.length > 8192) return { ok: false, reason: 'malformed' };
  const parts = token.split('.');
  if (parts.length !== 3) return { ok: false, reason: 'malformed' };
  let header;
  let claims;
  try {
    header = JSON.parse(Buffer.from(parts[0], 'base64url').toString('utf8'));
    claims = JSON.parse(Buffer.from(parts[1], 'base64url').toString('utf8'));
  } catch {
    return { ok: false, reason: 'malformed' };
  }
  if (!header || header.alg !== 'HS256') return { ok: false, reason: 'alg' };
  const key = keyring.keys.get(header.kid);
  if (!key) return { ok: false, reason: 'unknown-kid' };
  if (key.state === 'retired') return { ok: false, reason: 'retired-kid' };
  const want = createHmac('sha256', key.secret).update(`${parts[0]}.${parts[1]}`).digest();
  const got = Buffer.from(parts[2], 'base64url');
  if (got.length !== want.length || !timingSafeEqual(got, want)) return { ok: false, reason: 'signature' };
  if (!claims || typeof claims !== 'object' || typeof claims.exp !== 'number' || typeof claims.sub !== 'string') return { ok: false, reason: 'malformed' };
  const nowSec = nowMs / 1000;
  if (claims.exp + skewSec <= nowSec) return { ok: false, reason: 'expired' };
  if (typeof claims.iat === 'number' && claims.iat - skewSec > nowSec) return { ok: false, reason: 'not-yet-valid' };
  return { ok: true, claims, kid: header.kid };
}

/** An unsigned `alg: none` token, for the regression test. */
export function unsignedToken(claims) {
  return `${enc({ alg: 'none', typ: 'JWT' })}.${enc(claims)}.`;
}

/**
 * What it costs to carry the session in the token instead of an id, for a
 * 15-character user name (each character more is 4/3 of a byte more).
 * @param {Keyring} keyring
 * @param {{cartItems?: number}} [o] put this many cart lines in the token too (the anti-pattern)
 * @returns {{sessionIdCookie: number, tokenCookie: number, overhead: number}}
 */
export function tokenSize(keyring, { cartItems = 0 } = {}) {
  const claims = sessionClaims({ user: 'user-0000123456', jti: 'Qm9yZWQgaGVyZT8gSGkgeW', iatSec: 1_765_000_000, lifetimeSec: 900 });
  if (cartItems > 0) claims.cart = Array.from({ length: cartItems }, (_, i) => ({ sku: `sku-${String(100000 + i)}`, qty: 1, price: 1999 }));
  const token = signToken(claims, keyring);
  const sessionIdCookie = 'session='.length + 22; // 128 random bits, base64url
  const tokenCookie = 'session='.length + token.length;
  return { sessionIdCookie, tokenCookie, overhead: tokenCookie - sessionIdCookie };
}
