// Unit tests for algorithms/sorting/selectionsort.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { selectionSort } from '../../../../../algorithms/sorting/selectionsort/selection-sort.js';
import { describeSortContract } from '../../../../helpers/sorting-contract.js';

describeSortContract('selectionSort', selectionSort, { comparator: true });

describe('selectionSort', () => {
  it('is NOT stable: the long-distance swap jumps over an equal key', () => {
    const out = selectionSort([[2, 'a'], [2, 'b'], [1, 'c']], (x, y) => x[0] - y[0]);
    assert.deepEqual(out, [[1, 'c'], [2, 'b'], [2, 'a']]);
  });
  it('always makes n(n-1)/2 comparisons, even on sorted input', () => {
    let calls = 0;
    selectionSort([1, 2, 3, 4], (a, b) => { calls += 1; return a - b; });
    assert.equal(calls, 6);
  });
  it('sorts wide-range values', () => {
    assert.deepEqual(selectionSort([1e9, -1e9, 0]), [-1e9, 0, 1e9]);
  });
});
