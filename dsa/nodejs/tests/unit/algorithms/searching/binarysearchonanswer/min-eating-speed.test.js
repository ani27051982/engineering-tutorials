// Unit tests for algorithms/searching/binarysearchonanswer/min-eating-speed.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { minEatingSpeed } from '../../../../../algorithms/searching/binarysearchonanswer/min-eating-speed.js';

describe('minEatingSpeed', () => {
  it('solves the classic examples', () => {
    assert.equal(minEatingSpeed([3, 6, 7, 11], 8), 4);
    assert.equal(minEatingSpeed([30, 11, 23, 4, 20], 5), 30);
    assert.equal(minEatingSpeed([30, 11, 23, 4, 20], 6), 23);
  });
  it('returns 1 when there is plenty of time', () => assert.equal(minEatingSpeed([5, 5], 10), 1));
  it('is exact for huge piles (integer ceiling)', () => {
    assert.equal(minEatingSpeed([1_000_000_000], 2), 500_000_000);
    assert.equal(minEatingSpeed([1_000_000_000], 3), 333_333_334);
  });
  it('agrees with brute force on small inputs', () => {
    const piles = [7, 1, 12, 5];
    for (let h = piles.length; h <= 30; h += 1) {
      let k = 1;
      while (piles.reduce((sum, p) => sum + Math.ceil(p / k), 0) > h) k += 1;
      assert.equal(minEatingSpeed(piles, h), k, `h ${h}`);
    }
  });
  it('rejects empty piles, non-positive piles and impossible h', () => {
    assert.throws(() => minEatingSpeed([], 3), RangeError);
    assert.throws(() => minEatingSpeed([0], 1), RangeError);
    assert.throws(() => minEatingSpeed([3, 3], 1), RangeError);
  });
});
