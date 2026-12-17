// Unit tests for algorithms/sorting/bubblesort.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { bubbleSort } from '../../../../../algorithms/sorting/bubblesort/bubble-sort.js';
import { describeSortContract } from '../../../../helpers/sorting-contract.js';

describeSortContract('bubbleSort', bubbleSort, { comparator: true, stable: true });

describe('bubbleSort', () => {
  it('stops after one pass on sorted input (n - 1 comparisons)', () => {
    let calls = 0;
    bubbleSort([1, 2, 3, 4, 5], (a, b) => { calls += 1; return a - b; });
    assert.equal(calls, 4);
  });
  it('does n(n-1)/2 comparisons on reversed input', () => {
    let calls = 0;
    bubbleSort([5, 4, 3, 2, 1], (a, b) => { calls += 1; return a - b; });
    assert.equal(calls, 10);
  });
  it('handles negatives and duplicates', () => {
    assert.deepEqual(bubbleSort([0, -1, 3, -1, 3]), [-1, -1, 0, 3, 3]);
  });
});
