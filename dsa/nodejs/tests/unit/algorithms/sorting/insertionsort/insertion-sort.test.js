// Unit tests for algorithms/sorting/insertionsort.
//
// Author: Animesh Kumar Dubey
import { it } from 'node:test';
import assert from 'node:assert/strict';
import { insertionSort } from '../../../../../algorithms/sorting/insertionsort/insertion-sort.js';
import { describeSortContract } from '../../../../helpers/sorting-contract.js';

describeSortContract('insertionSort', insertionSort, { comparator: true, stable: true });

it('insertionSort handles a nearly sorted array (its best case)', () => {
  assert.deepEqual(insertionSort([1, 2, 4, 3, 5, 6]), [1, 2, 3, 4, 5, 6]);
});
