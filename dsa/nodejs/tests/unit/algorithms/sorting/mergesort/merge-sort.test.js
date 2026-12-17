// Unit tests for algorithms/sorting/mergesort (mergeSort and its merge step).
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { mergeSort, mergeSortedArrays } from '../../../../../algorithms/sorting/mergesort/merge-sort.js';
import { describeSortContract } from '../../../../helpers/sorting-contract.js';

describeSortContract('mergeSort', mergeSort, { comparator: true, stable: true });

describe('mergeSortedArrays', () => {
  it('merges two sorted arrays', () => {
    assert.deepEqual(mergeSortedArrays([1, 4, 9], [2, 3, 10, 11]), [1, 2, 3, 4, 9, 10, 11]);
    assert.deepEqual(mergeSortedArrays([], [1]), [1]);
    assert.deepEqual(mergeSortedArrays([], []), []);
  });
  it('takes from the first array on ties (stability)', () => {
    const a = [{ k: 1, from: 'a' }];
    const b = [{ k: 1, from: 'b' }];
    assert.deepEqual(mergeSortedArrays(a, b, (x, y) => x.k - y.k).map((x) => x.from), ['a', 'b']);
  });
});
