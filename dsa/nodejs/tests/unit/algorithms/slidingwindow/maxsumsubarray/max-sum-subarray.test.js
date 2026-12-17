// Unit tests for algorithms/slidingwindow/maxsumsubarray.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { maxSumSubarray } from '../../../../../algorithms/slidingwindow/maxsumsubarray/max-sum-subarray.js';

describe('maxSumSubarray', () => {
  it('solves the classic example', () => assert.equal(maxSumSubarray([2, 1, 5, 1, 3, 2], 3), 9));
  it('handles k = 1 and k = n', () => {
    assert.equal(maxSumSubarray([4, -1, 7], 1), 7);
    assert.equal(maxSumSubarray([4, -1, 7], 3), 10);
  });
  it('handles all-negative input', () => assert.equal(maxSumSubarray([-5, -2, -9, -1], 2), -7));
  it('finds a best window at the end', () => assert.equal(maxSumSubarray([0, 0, 0, 5, 6], 2), 11));
  it('throws RangeError when k is out of range or not an integer', () => {
    assert.throws(() => maxSumSubarray([1, 2], 0), RangeError);
    assert.throws(() => maxSumSubarray([1, 2], 3), RangeError);
    assert.throws(() => maxSumSubarray([], 1), RangeError);
    assert.throws(() => maxSumSubarray([1, 2], 1.5), RangeError);
  });
});
