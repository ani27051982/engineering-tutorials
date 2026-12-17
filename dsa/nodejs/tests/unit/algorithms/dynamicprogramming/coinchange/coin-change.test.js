// Unit tests for algorithms/dynamicprogramming/coinchange.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { coinChange } from '../../../../../algorithms/dynamicprogramming/coinchange/coin-change.js';

describe('coinChange', () => {
  it('beats greedy', () => assert.equal(coinChange([1, 3, 4], 6), 2));
  it('returns -1 when impossible and 0 for amount 0', () => {
    assert.equal(coinChange([2], 3), -1);
    assert.equal(coinChange([1], 0), 0);
    assert.equal(coinChange([], 5), -1);
  });
  it('validates input', () => {
    assert.throws(() => coinChange([0], 3), RangeError);
    assert.throws(() => coinChange([1], -1), RangeError);
  });
});
