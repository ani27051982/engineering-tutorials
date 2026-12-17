// Unit tests for algorithms/math/gcdlcm.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { gcd, lcm } from '../../../../../algorithms/math/gcdlcm/gcd-lcm.js';

describe('gcd', () => {
  it('computes common divisors', () => {
    assert.equal(gcd(12, 18), 6);
    assert.equal(gcd(17, 5), 1);
    assert.equal(gcd(48, 180), 12);
  });
  it('handles zeros', () => {
    assert.equal(gcd(0, 0), 0);
    assert.equal(gcd(7, 0), 7);
    assert.equal(gcd(0, -7), 7);
  });
  it('is never negative', () => assert.equal(gcd(-4, -6), 2));
  it('is fast on consecutive Fibonacci numbers', () => assert.equal(gcd(1836311903, 1134903170), 1));
});

describe('lcm', () => {
  it('computes common multiples', () => {
    assert.equal(lcm(4, 6), 12);
    assert.equal(lcm(7, 3), 21);
    assert.equal(lcm(-4, 6), 12);
  });
  it('is 0 when either input is 0', () => {
    assert.equal(lcm(0, 5), 0);
    assert.equal(lcm(0, 0), 0);
  });
  it('stays exact beyond 32 bits', () => assert.equal(lcm(123456, 789012), 8117355456));
});
