// Unit tests for algorithms/sorting/heapsort.
//
// Author: Animesh Kumar Dubey
import { it } from 'node:test';
import assert from 'node:assert/strict';
import { heapSort } from '../../../../../algorithms/sorting/heapsort/heap-sort.js';
import { describeSortContract } from '../../../../helpers/sorting-contract.js';

describeSortContract('heapSort', heapSort, { comparator: true });

it('heapSort sorts an odd-length array whose last internal node has one child', () => {
  assert.deepEqual(heapSort([9, 7, 8, 1, 2, 3]), [1, 2, 3, 7, 8, 9]);
});
