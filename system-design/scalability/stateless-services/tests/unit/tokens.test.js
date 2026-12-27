/**
 * Signed tokens: round trip, tampering, alg none, unknown and retired
 * keys, expiry with clock skew, rotation, and what a token costs in bytes.
 *
 * Author: Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { STATELESS_TOKENS } from '../../src/app.js';
import { Keyring, signToken, SKEW_SEC, tokenSize, unsignedToken, verifyToken } from '../../src/tokens.js';
import { single } from '../helpers.js';

const NOW = 1_765_000_000_000;
const claims = (o = {}) => ({ sub: 'ann', jti: 'j1', iat: NOW / 1000, exp: NOW / 1000 + 900, ...o });

describe('signToken / verifyToken', () => {
  it('round trip: claims back, with the kid that signed it', () => {
    const ring = new Keyring({ seed: 't' });
    const v = verifyToken(signToken(claims(), ring), ring, NOW);
    assert.equal(v.ok, true);
    assert.equal(v.claims.sub, 'ann');
    assert.equal(v.kid, 'k1');
  });

  it('rejects a changed payload, a changed signature and garbage', () => {
    const ring = new Keyring({ seed: 't' });
    const [h, p, s] = signToken(claims(), ring).split('.');
    const evil = Buffer.from(JSON.stringify(claims({ sub: 'admin' }))).toString('base64url');
    assert.equal(verifyToken(`${h}.${evil}.${s}`, ring, NOW).reason, 'signature');
    assert.equal(verifyToken(`${h}.${p}.${s.slice(0, -2)}AA`, ring, NOW).reason, 'signature');
    assert.equal(verifyToken('a.b', ring, NOW).reason, 'malformed');
    assert.equal(verifyToken('x'.repeat(9000), ring, NOW).reason, 'malformed');
    assert.equal(verifyToken('!!.!!.!!', ring, NOW).reason, 'malformed');
  });

  it('a token signed by another keyring (another secret) is rejected', () => {
    const a = new Keyring({ seed: 'a' });
    const b = new Keyring({ seed: 'b' });
    assert.equal(verifyToken(signToken(claims(), a), b, NOW).reason, 'signature');
  });

  it('expired (beyond the skew) and not-yet-valid tokens are rejected', () => {
    const ring = new Keyring({ seed: 't' });
    const t = signToken(claims(), ring);
    assert.equal(verifyToken(t, ring, NOW + 900_000 + (SKEW_SEC - 1) * 1000).ok, true);
    assert.equal(verifyToken(t, ring, NOW + 900_000 + SKEW_SEC * 1000).reason, 'expired');
    const future = signToken(claims({ iat: NOW / 1000 + 600 }), ring);
    assert.equal(verifyToken(future, ring, NOW).reason, 'not-yet-valid');
  });
});

describe('Keyring rotation', () => {
  it('after rotate, new tokens use the new key and old ones still verify', () => {
    const ring = new Keyring({ seed: 't' });
    const old = signToken(claims(), ring);
    assert.equal(ring.rotate(), 'k2');
    const fresh = signToken(claims(), ring);
    assert.equal(verifyToken(fresh, ring, NOW).kid, 'k2');
    assert.equal(verifyToken(old, ring, NOW).kid, 'k1');
    assert.deepEqual(ring.accepted(), ['k1', 'k2']);
  });

  it('a retired key is refused; the active key cannot be retired; unknown kids are refused', () => {
    const ring = new Keyring({ seed: 't' });
    const old = signToken(claims(), ring);
    ring.rotate('k2');
    ring.retire('k1');
    assert.equal(verifyToken(old, ring, NOW).reason, 'retired-kid');
    assert.throws(() => ring.retire('k2'));
    const other = new Keyring({ seed: 't', firstKid: 'k9' });
    assert.equal(verifyToken(signToken(claims(), other), ring, NOW).reason, 'unknown-kid');
  });
});

describe('tokenSize', () => {
  it('a token cookie is seven times a session id cookie, and grows with what you put in it', () => {
    const ring = new Keyring({ seed: 't' });
    const plain = tokenSize(ring);
    assert.equal(plain.sessionIdCookie, 30);
    assert.equal(plain.tokenCookie, 224);
    // The same size as the cookie the shop really sends.
    const { login } = single(STATELESS_TOKENS);
    assert.equal(`session=${login('user-0000123456')}`.length, plain.tokenCookie);
    assert.ok(tokenSize(ring, { cartItems: 40 }).tokenCookie > 2000);
  });

  it('unsignedToken builds an alg none token (for the regression test)', () => {
    assert.ok(unsignedToken({ sub: 'x' }).endsWith('.'));
  });
});
