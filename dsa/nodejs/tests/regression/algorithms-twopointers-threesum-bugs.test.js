// Named regression tests for three sum. The test name says which bug; the comment says what
// the broken version did.
//
// Author: Animesh Kumar Dubey
import { it } from 'node:test';
import assert from 'node:assert/strict';
import { threeSum } from '../../algorithms/twopointers/threesum/three-sum.js';

it('threeSum reports each value triplet once on many duplicates', () => {
  // Broken version: no skipping of equal values reported [0, 0, 0] six times.
  assert.deepEqual(threeSum([0, 0, 0, 0, 0], 0), [[0, 0, 0]]);
  assert.deepEqual(threeSum([-2, 0, 0, 2, 2], 0), [[-2, 0, 2]]);
});

it('threeSum honours a non-zero target', () => {
  // Broken version: target hard-coded to 0.
  assert.deepEqual(threeSum([1, 2, 3, 4, 5], 9), [[1, 3, 5], [2, 3, 4]]);
});

it('threeSum keeps triplets that use a repeated first value', () => {
  // Broken version: skipping when a[i] === a[i + 1] (instead of a[i - 1]) lost [-1, -1, 2].
  assert.deepEqual(threeSum([-1, 0, 1, 2, -1, -4], 0), [[-1, -1, 2], [-1, 0, 1]]);
});
