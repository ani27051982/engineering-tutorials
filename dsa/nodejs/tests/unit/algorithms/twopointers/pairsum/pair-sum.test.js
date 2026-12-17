// Unit tests for algorithms/twopointers/pairsum.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { pairSum } from '../../../../../algorithms/twopointers/pairsum/pair-sum.js';

describe('pairSum', () => {
  it('finds a pair or returns []', () => {
    assert.deepEqual(pairSum([1, 2, 4, 7, 11, 15], 15), [2, 4]);
    assert.deepEqual(pairSum([1, 2, 3], 7), []);
    assert.deepEqual(pairSum([], 0), []);
    assert.deepEqual(pairSum([5], 10), []); // one element cannot pair with itself
  });
});
