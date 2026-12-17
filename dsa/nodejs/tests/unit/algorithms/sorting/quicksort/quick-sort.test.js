// Unit tests for algorithms/sorting/quicksort.
//
// Author: Animesh Kumar Dubey
import { it } from 'node:test';
import assert from 'node:assert/strict';
import { quickSort } from '../../../../../algorithms/sorting/quicksort/quick-sort.js';
import { describeSortContract } from '../../../../helpers/sorting-contract.js';

describeSortContract('quickSort', quickSort, { comparator: true });

it('quickSort handles many duplicates mixed with distinct values', () => {
  assert.deepEqual(quickSort([2, 1, 2, 3, 2, 1, 2]), [1, 1, 2, 2, 2, 2, 3]);
});
