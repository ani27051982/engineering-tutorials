// Unit tests for algorithms/greedy/fractionalknapsack.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { fractionalKnapsack } from '../../../../../algorithms/greedy/fractionalknapsack/fractional-knapsack.js';

const close = (actual, expected) => assert.ok(Math.abs(actual - expected) <= 1e-9, `${actual} vs ${expected}`);

describe('fractionalKnapsack', () => {
  it('returns 0 with no items or no capacity', () => {
    assert.equal(fractionalKnapsack([], [], 10), 0);
    assert.equal(fractionalKnapsack([5], [10], 0), 0);
  });
  it('solves the classic example', () => close(fractionalKnapsack([10, 20, 30], [60, 100, 120], 50), 240));
  it('takes everything when it all fits', () => close(fractionalKnapsack([1, 2], [3, 4], 100), 7));
  it('splits the last item', () => close(fractionalKnapsack([3], [10], 1), 10 / 3));
  it('handles zero-value items', () => close(fractionalKnapsack([2, 2], [0, 4], 3), 4));
  it('throws RangeError on invalid input', () => {
    assert.throws(() => fractionalKnapsack([1, 2], [1], 3), RangeError);
    assert.throws(() => fractionalKnapsack([1], [1], -1), RangeError);
    assert.throws(() => fractionalKnapsack([0], [5], 3), RangeError);
    assert.throws(() => fractionalKnapsack([1], [-1], 1), RangeError);
  });
});
