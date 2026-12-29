// Named regression tests for SORTING bugs that are easy to reintroduce.
// The test name says which bug; the comment says what the broken version did.
//
// Author: Animesh Kumar Dubey
import { it } from 'node:test';
import assert from 'node:assert/strict';
import { bubbleSort } from '../../algorithms/sorting/bubblesort/bubble-sort.js';
import { bucketSort } from '../../algorithms/sorting/bucketsort/bucket-sort.js';
import { countingSort } from '../../algorithms/sorting/countingsort/counting-sort.js';
import { mergeSort } from '../../algorithms/sorting/mergesort/merge-sort.js';
import { radixSort } from '../../algorithms/sorting/radixsort/radix-sort.js';
import { timSort } from '../../algorithms/sorting/timsort/tim-sort.js';

/** @param {[number, string]} a @param {[number, string]} b */
const byKey = (a, b) => a[0] - b[0];
/** @param {[number, string]} r */
const keyOf = (r) => r[0];

it('bucket_sort_maximum_lands_in_bucket_n', () => {
  // Broken version: bucket = (key - min) * n / (max - min) puts the maximum in bucket n (out of range).
  assert.deepEqual(bucketSort([5, 1, 5, 3]), [1, 3, 5, 5]);
  assert.deepEqual(bucketSort([0, 10]), [0, 10]);
});

it('bucket_sort_rounded_index_reaches_bucket_n', () => {
  // Broken version: no cap. For a span above 2^52 the quotient n - n/width can be rounded up to n.
  const big = 2 ** 52;
  assert.deepEqual(bucketSort([big, 0, -big]), [-big, 0, big]);
});

it('radix_sort_negative_numbers', () => {
  // Broken version: digit = key % 10 without shifting; -45 % 10 === -5 is not a bucket.
  assert.deepEqual(radixSort([170, -45, 75, -90, -802, 24, -2, 66, 0]), [-802, -90, -45, -2, 0, 24, 66, 75, 170]);
  assert.deepEqual(radixSort([[-5, 'b'], [3, 'x'], [-5, 'a']], keyOf), [[-5, 'b'], [-5, 'a'], [3, 'x']]);
});

it('tim_sort_reverses_non_strict_descending_run', () => {
  // Broken version: treats 5b, 5a, 4 as one descending run and reverses it, swapping 5b and 5a.
  const records = [[5, 'b'], [5, 'a'], [4, 'z'], [4, 'y'], [3, 'q']];
  assert.deepEqual(timSort(records, byKey), [[3, 'q'], [4, 'z'], [4, 'y'], [5, 'b'], [5, 'a']]);
  // Long enough (70) that real runs are merged, not just one insertion-sorted block.
  const long = Array.from({ length: 70 }, (_, i) => [Math.floor((69 - i) / 3), `t${i}`]);
  const expected = [...long].sort(byKey); // Array#sort is stable in V8 (and required to be since ES2019)
  assert.deepEqual(timSort(long, byKey), expected);
});

it('counting_sort_forward_placement_unstable', () => {
  // Broken version: walks the input LEFT to right while decrementing end positions → ties reversed.
  assert.deepEqual(countingSort([[1, 'd'], [1, 'c'], [0, 'x'], [1, 'b']], keyOf), [[0, 'x'], [1, 'd'], [1, 'c'], [1, 'b']]);
});

it('bubble_sort_no_early_exit', () => {
  // Broken version: always runs n-1 passes; sorted input of 100 costs 4950 comparisons, not 99.
  let comparisons = 0;
  const counting = (/** @type {number} */ a, /** @type {number} */ b) => {
    comparisons += 1;
    return a - b;
  };
  const sorted = Array.from({ length: 100 }, (_, i) => i);
  assert.deepEqual(bubbleSort(sorted, counting), sorted);
  assert.equal(comparisons, 99, 'exactly one pass over already sorted input');
});

it('merge_sort_takes_right_on_tie', () => {
  // Broken version: merge uses `< 0` instead of `<= 0`, so the right half wins ties.
  assert.deepEqual(mergeSort([[1, 'd'], [1, 'c'], [1, 'b'], [1, 'a']], byKey), [[1, 'd'], [1, 'c'], [1, 'b'], [1, 'a']]);
});
