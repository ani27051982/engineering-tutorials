// Unit tests for algorithms/math/sieve.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { sieve } from '../../../../../algorithms/math/sieve/sieve.js';

describe('sieve', () => {
  it('returns [] below 2, including negatives', () => {
    for (const n of [-10, 0, 1]) assert.deepEqual(sieve(n), []);
  });
  it('includes n when it is prime', () => {
    assert.deepEqual(sieve(2), [2]);
    assert.deepEqual(sieve(3), [2, 3]);
    assert.deepEqual(sieve(30), [2, 3, 5, 7, 11, 13, 17, 19, 23, 29]);
  });
  it('excludes perfect squares of primes', () => assert.ok(!sieve(49).includes(49)));
  it('counts the primes below 10,000', () => assert.equal(sieve(10_000).length, 1229));
});
