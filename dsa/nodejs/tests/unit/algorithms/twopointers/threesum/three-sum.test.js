// Unit tests for algorithms/twopointers/threesum.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { threeSum } from '../../../../../algorithms/twopointers/threesum/three-sum.js';

describe('threeSum', () => {
  it('returns [] for fewer than three numbers', () => {
    assert.deepEqual(threeSum([], 0), []);
    assert.deepEqual(threeSum([0, 0], 0), []);
  });
  it('solves the classic example in sorted order', () => {
    assert.deepEqual(threeSum([-1, 0, 1, 2, -1, -4], 0), [[-1, -1, 2], [-1, 0, 1]]);
  });
  it('removes duplicate triplets', () => assert.deepEqual(threeSum([0, 0, 0, 0], 0), [[0, 0, 0]]));
  it('supports any target', () => assert.deepEqual(threeSum([1, 2, 3, 4, 5], 12), [[3, 4, 5]]));
  it('returns [] when nothing matches', () => assert.deepEqual(threeSum([1, 2, 3], 100), []));
  it('does not mutate the input', () => {
    const nums = Object.freeze([3, -1, -2]);
    assert.deepEqual(threeSum(nums, 0), [[-2, -1, 3]]);
  });
});
