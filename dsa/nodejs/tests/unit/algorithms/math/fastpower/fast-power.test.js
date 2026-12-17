// Unit tests for algorithms/math/fastpower.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { FAST_POWER_MAX_MOD, fastPower } from '../../../../../algorithms/math/fastpower/fast-power.js';

describe('fastPower', () => {
  it('computes modular powers', () => {
    assert.equal(fastPower(2, 10, 1000), 24);
    assert.equal(fastPower(3, 200, 13), 9);
    assert.equal(fastPower(7, 1, 100), 7);
  });
  it('treats exp = 0 as 1 % mod (0^0 = 1)', () => {
    assert.equal(fastPower(0, 0, 7), 1);
    assert.equal(fastPower(9, 0, 1), 0);
  });
  it('normalises a negative base', () => assert.equal(fastPower(-2, 3, 5), 2));
  it('stays exact at the largest modulus and exponent', () => {
    // Fermat: a^(p-1) = 1 mod p for a prime p not dividing a; 94906249 is prime.
    assert.equal(fastPower(2, 94906248, 94906249), 1);
    assert.ok(fastPower(2 ** 31 - 1, 2 ** 31 - 1, FAST_POWER_MAX_MOD) < FAST_POWER_MAX_MOD);
  });
  it('throws RangeError on a negative exponent or a bad modulus', () => {
    assert.throws(() => fastPower(2, -1, 5), RangeError);
    assert.throws(() => fastPower(2, 3, 0), RangeError);
    assert.throws(() => fastPower(2, 3, FAST_POWER_MAX_MOD + 1), RangeError);
    assert.throws(() => fastPower(2, 0.5, 5), RangeError);
  });
});
