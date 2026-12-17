// Unit tests for algorithms/divideandconquer/mergesort (inversion counting).
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { mergeSortCountInversions } from '../../../../../algorithms/divideandconquer/mergesort/merge-sort-inversions.js';

describe('mergeSortCountInversions', () => {
  it('handles empty and single inputs', () => {
    assert.deepEqual(mergeSortCountInversions([]), { sorted: [], inversions: 0 });
    assert.deepEqual(mergeSortCountInversions([4]), { sorted: [4], inversions: 0 });
  });
  it('counts 0 for sorted and n(n-1)/2 for strictly decreasing input', () => {
    assert.equal(mergeSortCountInversions([1, 2, 3, 4]).inversions, 0);
    assert.deepEqual(mergeSortCountInversions([5, 4, 3, 2, 1]), { sorted: [1, 2, 3, 4, 5], inversions: 10 });
  });
  it('counts a mixed example', () => {
    assert.deepEqual(mergeSortCountInversions([2, 4, 1, 3, 5]), { sorted: [1, 2, 3, 4, 5], inversions: 3 });
  });
  it('does not count equal values', () => {
    assert.equal(mergeSortCountInversions([3, 3, 1, 1]).inversions, 4);
    assert.equal(mergeSortCountInversions([2, 2, 2]).inversions, 0);
  });
  it('handles negatives and does not mutate the input', () => {
    const items = Object.freeze([0, -1, -2]);
    assert.deepEqual(mergeSortCountInversions(items), { sorted: [-2, -1, 0], inversions: 3 });
  });
});
