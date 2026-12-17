// Unit tests for algorithms/sorting/countingsort.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { countingSort } from '../../../../../algorithms/sorting/countingsort/counting-sort.js';
import { describeSortContract } from '../../../../helpers/sorting-contract.js';

describeSortContract('countingSort', countingSort);

it('countingSort rejects non-integers', () => {
  assert.throws(() => countingSort([1, 2.5]), TypeError);
});

describe('countingSort with a key extractor', () => {
  it('sorts records by an integer key and keeps equal keys in input order (right-to-left placement)', () => {
    const records = [[3, 'a'], [1, 'b'], [3, 'c'], [2, 'd'], [1, 'e']];
    assert.deepEqual(countingSort(records, (r) => r[0]), [[1, 'b'], [1, 'e'], [2, 'd'], [3, 'a'], [3, 'c']]);
  });
  it('handles negative keys', () => {
    assert.deepEqual(countingSort([[-5, 'x'], [0, 'y'], [-5, 'z']], (r) => r[0]), [[-5, 'x'], [-5, 'z'], [0, 'y']]);
  });
  it('rejects a non-integer key', () => {
    assert.throws(() => countingSort([{ k: 0.5 }], (r) => r.k), TypeError);
  });
});
