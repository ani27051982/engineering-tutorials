// Unit tests for algorithms/sorting/radixsort.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { radixSort } from '../../../../../algorithms/sorting/radixsort/radix-sort.js';
import { describeSortContract } from '../../../../helpers/sorting-contract.js';

describeSortContract('radixSort', radixSort);

describe('radixSort', () => {
  it('sorts the classic multi-digit example', () => {
    assert.deepEqual(radixSort([170, 45, 75, 90, 802, 24, 2, 66]), [2, 24, 45, 66, 75, 90, 170, 802]);
  });
  it('sorts negatives by shifting with the minimum', () => {
    assert.deepEqual(radixSort([-3, -1, -2, -10, -7]), [-10, -7, -3, -2, -1]);
    assert.deepEqual(radixSort([10, -10, 0]), [-10, 0, 10]);
  });
  it('sorts keys up to 2·10^9 apart and runs one pass when all keys are equal', () => {
    assert.deepEqual(radixSort([1e9, -1e9, 999999999]), [-1e9, 999999999, 1e9]);
    assert.deepEqual(radixSort([4, 4, 4]), [4, 4, 4]);
  });
  it('sorts records by an integer key extractor, stably', () => {
    const records = [[170, 'f'], [45, 'e'], [170, 'd'], [2, 'c']];
    assert.deepEqual(radixSort(records, (r) => r[0]), [[2, 'c'], [45, 'e'], [170, 'f'], [170, 'd']]);
  });
  it('rejects non-integer keys with TypeError', () => {
    assert.throws(() => radixSort([1, 2.5]), TypeError);
    assert.throws(() => radixSort([1, Number.NaN]), TypeError);
  });
  it('sorts keys whose range is wider than 2^53', () => {
    // max - min reaches 2^54, where neighbouring integers share one double.
    const max = Number.MAX_SAFE_INTEGER;
    assert.deepEqual(radixSort([max, max - 1, -max, 0, max - 3, 1 - max]), [-max, 1 - max, 0, max - 3, max - 1, max]);
    const records = [[max, 'b'], [-max, 'z'], [max, 'a'], [-max, 'y']];
    assert.deepEqual(radixSort(records, (r) => r[0]), [[-max, 'z'], [-max, 'y'], [max, 'b'], [max, 'a']]);
  });
});
