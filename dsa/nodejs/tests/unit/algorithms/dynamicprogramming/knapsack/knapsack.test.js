// Unit tests for algorithms/dynamicprogramming/knapsack.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { knapsack } from '../../../../../algorithms/dynamicprogramming/knapsack/knapsack.js';

describe('knapsack', () => {
  it('uses each item at most once', () => {
    assert.equal(knapsack([1, 3, 4, 5], [1, 4, 5, 7], 7), 9);
    assert.equal(knapsack([2], [3], 4), 3); // unbounded would give 6
  });
  it('handles empty input and items that never fit', () => {
    assert.equal(knapsack([], [], 10), 0);
    assert.equal(knapsack([5], [10], 4), 0);
  });
  it('validates input', () => {
    assert.throws(() => knapsack([1], [], 3), RangeError);
    assert.throws(() => knapsack([1], [1], -1), RangeError);
  });
  it('adds values past 32 bits exactly', () => {
    assert.equal(knapsack([1, 1], [2_000_000_000, 2_000_000_000], 2), 4_000_000_000);
    assert.equal(knapsack([1, 1], [Number.MAX_SAFE_INTEGER - 1, 1], 2), Number.MAX_SAFE_INTEGER);
  });
  it('refuses a total above 2^53 - 1 instead of rounding it', () => {
    // 2^53 - 1 + 2 = 2^53 + 1 is not a double: the sum silently becomes 2^53.
    assert.throws(() => knapsack([1, 1], [Number.MAX_SAFE_INTEGER, 2], 2), RangeError);
  });
});
