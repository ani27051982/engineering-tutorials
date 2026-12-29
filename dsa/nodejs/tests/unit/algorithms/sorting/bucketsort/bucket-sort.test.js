// Unit tests for algorithms/sorting/bucketsort.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { bucketSort } from '../../../../../algorithms/sorting/bucketsort/bucket-sort.js';
import { describeSortContract } from '../../../../helpers/sorting-contract.js';

describeSortContract('bucketSort', bucketSort);

describe('bucketSort', () => {
  it('puts the maximum in the last bucket, not one past it', () => {
    assert.deepEqual(bucketSort([5, 1, 5, 3]), [1, 3, 5, 5]);
  });
  it('handles a range of 2·10^9 (the bucket product exceeds 32 bits)', () => {
    assert.deepEqual(bucketSort([1e9, -1e9, 0, 7, -7]), [-1e9, -7, 0, 7, 1e9]);
  });
  it('keeps the maximum in the last bucket when rounding lifts the index to n', () => {
    const big = 2 ** 52; // max - min + 1 = 2^53 + 1 is itself rounded, to 2^53
    assert.deepEqual(bucketSort([big, -big]), [-big, big]);
    assert.deepEqual(bucketSort([big, 1, -big, -1, 0]), [-big, -1, 0, 1, big]);
  });
  it('degrades gracefully when every key lands in one bucket', () => {
    const input = [1000, 1, 2, 3, 4, 5, 6, 7, 8, 9];
    assert.deepEqual(bucketSort(input), [1, 2, 3, 4, 5, 6, 7, 8, 9, 1000]);
  });
  it('sorts records by key and keeps equal keys in input order', () => {
    const records = [[2, 'b'], [1, 'x'], [2, 'a']];
    assert.deepEqual(bucketSort(records, (r) => r[0]), [[1, 'x'], [2, 'b'], [2, 'a']]);
  });
  it('rejects non-integer keys with TypeError', () => {
    assert.throws(() => bucketSort([0.5, 1]), TypeError);
  });
});
