// Unit tests for algorithms/backtracking/subsets.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { subsets } from '../../../../../algorithms/backtracking/subsets/subsets.js';

describe('subsets', () => {
  it('returns [[]] for no items', () => assert.deepEqual(subsets([]), [[]]));
  it('lists subsets in backtracking pre-order', () => {
    assert.deepEqual(subsets([1, 2, 3]), [[], [1], [1, 2], [1, 2, 3], [1, 3], [2], [2, 3], [3]]);
  });
  it('keeps input order and duplicates', () => {
    assert.deepEqual(subsets([2, 2]), [[], [2], [2, 2], [2]]);
    assert.deepEqual(subsets([3, 1]), [[], [3], [3, 1], [1]]);
  });
  it('produces 2^n subsets', () => assert.equal(subsets([1, 2, 3, 4, 5, 6, 7, 8, 9, 10]).length, 1024));
  it('returns independent copies and does not mutate the input', () => {
    const items = Object.freeze([1, 2]);
    const result = subsets(items);
    result[1].push(99);
    assert.deepEqual(result[2], [1, 2]);
  });
});
