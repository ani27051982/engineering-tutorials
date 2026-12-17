// Named regression tests for the math lessons. The test name says which bug; the comment says
// what the broken version did.
//
// Author: Animesh Kumar Dubey
import { it } from 'node:test';
import assert from 'node:assert/strict';
import { gcd, lcm } from '../../algorithms/math/gcdlcm/gcd-lcm.js';
import { sieve } from '../../algorithms/math/sieve/sieve.js';
import { fastPower } from '../../algorithms/math/fastpower/fast-power.js';
import { modInverse } from '../../algorithms/math/modularinverse/modular-inverse.js';

it('gcd is never negative', () => {
  // Broken version: Euclid on raw values with JS % returned -6.
  assert.equal(gcd(-12, 18), 6);
  assert.equal(gcd(12, -18), 6);
  assert.equal(gcd(-12, -18), 6);
});

it('lcm does not overflow 32 bits and handles lcm(0, 0)', () => {
  // Broken versions: (a * b) | 0 style 32-bit math; dividing by gcd(0, 0) = 0 gave NaN.
  assert.equal(lcm(123456, 789012), 8117355456);
  assert.equal(lcm(0, 0), 0);
});

it('sieve includes n itself when it is prime', () => {
  // Broken version: `< n` bound dropped 97.
  assert.equal(sieve(97).at(-1), 97);
});

it('sieve returns [] for a negative n without allocating', () => {
  // Broken version: new Uint8Array(n + 1) threw a RangeError for n = -5.
  assert.deepEqual(sieve(-5), []);
});

it('fastPower normalises a negative base into [0, mod)', () => {
  // Broken version: JS % returned -3 for (-3)^1 mod 7.
  assert.equal(fastPower(-3, 1, 7), 4);
  assert.equal(fastPower(-2, 3, 5), 2);
});

it('fastPower returns 0 for any exponent when mod = 1', () => {
  // Broken version: result initialised to 1 instead of 1 % mod.
  assert.equal(fastPower(5, 0, 1), 0);
  assert.equal(fastPower(0, 0, 1), 0);
});

it('modInverse normalises a negative coefficient (-3 mod 11 is 7)', () => {
  assert.equal(modInverse(-3, 11), 7);
  assert.equal(modInverse(3, 11), 4);
});

it('modInverse throws when no inverse exists instead of returning 0 or 1', () => {
  assert.throws(() => modInverse(2, 4), RangeError);
  assert.throws(() => modInverse(0, 5), RangeError);
});
