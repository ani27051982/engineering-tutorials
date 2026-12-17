// Unit tests for algorithms/searching/binarysearchonanswer/ship-within-days.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { shipWithinDays } from '../../../../../algorithms/searching/binarysearchonanswer/ship-within-days.js';

/**
 * Brute force: the smallest capacity from max(weights) upward that fits.
 * @param {number[]} weights
 * @param {number} days
 */
function bruteForce(weights, days) {
  for (let capacity = Math.max(...weights); ; capacity += 1) {
    let used = 1;
    let load = 0;
    for (const w of weights) {
      if (load + w > capacity) { used += 1; load = 0; }
      load += w;
    }
    if (used <= days) return capacity;
  }
}

describe('shipWithinDays', () => {
  it('solves the classic examples', () => {
    assert.equal(shipWithinDays([1, 2, 3, 4, 5, 6, 7, 8, 9, 10], 5), 15);
    assert.equal(shipWithinDays([3, 2, 2, 4, 1, 4], 3), 6);
    assert.equal(shipWithinDays([1, 2, 3, 1, 1], 4), 3);
  });
  it('is bounded by the heaviest package and by the total', () => {
    assert.equal(shipWithinDays([1, 9, 1], 3), 9);
    assert.equal(shipWithinDays([5, 5, 5], 1), 15);
    assert.equal(shipWithinDays([1, 2, 3], 10), 3);
  });
  it('agrees with brute force on small inputs', () => {
    const weights = [4, 1, 7, 3, 3, 9, 2];
    for (let days = 1; days <= weights.length + 1; days += 1) {
      assert.equal(shipWithinDays(weights, days), bruteForce(weights, days), `days ${days}`);
    }
  });
  it('rejects empty weights, non-positive weights and days < 1', () => {
    assert.throws(() => shipWithinDays([], 1), RangeError);
    assert.throws(() => shipWithinDays([0, 1], 1), RangeError);
    assert.throws(() => shipWithinDays([2, -1], 1), RangeError);
    assert.throws(() => shipWithinDays([1, 2], 0), RangeError);
    assert.throws(() => shipWithinDays([1, 2], 1.5), RangeError);
  });
});
