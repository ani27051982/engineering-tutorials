// Unit tests for algorithms/dynamicprogramming/longestincreasingsubsequence.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { lisLength, lisSequence } from '../../../../../algorithms/dynamicprogramming/longestincreasingsubsequence/longest-increasing-subsequence.js';

/** True when `seq` is a strictly increasing subsequence of `nums`. */
function isIncreasingSubsequence(seq, nums) {
  let j = 0;
  for (const x of nums) if (j < seq.length && x === seq[j]) j += 1;
  return j === seq.length && seq.every((x, i) => i === 0 || seq[i - 1] < x);
}

describe('lisLength', () => {
  it('handles empty and single inputs', () => {
    assert.equal(lisLength([]), 0);
    assert.equal(lisLength([42]), 1);
  });
  it('is strict: equal values do not extend', () => {
    assert.equal(lisLength([7, 7, 7, 7]), 1);
    assert.equal(lisLength([1, 2, 2, 3]), 3);
  });
  it('handles sorted, reversed and negative inputs', () => {
    assert.equal(lisLength([1, 2, 3, 4, 5]), 5);
    assert.equal(lisLength([5, 4, 3, 2, 1]), 1);
    assert.equal(lisLength([-5, -1, -3, 0]), 3);
  });
  it('solves the classic example', () => assert.equal(lisLength([10, 9, 2, 5, 3, 7, 101, 18]), 4));
});

describe('lisSequence', () => {
  it('returns [] for an empty array', () => assert.deepEqual(lisSequence([]), []));
  it('returns the index-lexicographically smallest LIS', () => {
    assert.deepEqual(lisSequence([10, 9, 2, 5, 3, 7, 101, 18]), [2, 5, 7, 101]);
    assert.deepEqual(lisSequence([3, 1, 2]), [1, 2]);
    assert.deepEqual(lisSequence([5, 4, 3]), [5]);
  });
  it('is a valid increasing subsequence whose length matches lisLength', () => {
    const nums = [0, 8, 4, 12, 2, 10, 6, 14, 1, 9, 5, 13, 3, 11, 7, 15];
    const seq = lisSequence(nums);
    assert.equal(seq.length, lisLength(nums));
    assert.ok(isIncreasingSubsequence(seq, nums));
  });
  it('does not mutate the input', () => {
    const nums = Object.freeze([3, 1, 2]);
    assert.deepEqual(lisSequence(nums), [1, 2]);
    assert.equal(lisLength(nums), 2);
  });
});
