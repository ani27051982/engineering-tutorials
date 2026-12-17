/**
 * Merge sort and its heart, the two-pointer merge of two sorted arrays.
 *
 * @module algorithms/sorting/mergesort/merge-sort
 *
 * @author Animesh Kumar Dubey
 */
import { ascending } from '../comparators.js';

/** @template T @typedef {import('../comparators.js').Comparator<T>} Comparator */

/**
 * Merges two sorted arrays into one new sorted array, with one pointer per input.
 * Ties take from `a` first, which is what makes merge sort stable.
 * Time O(n + m), space O(n + m).
 * @template T
 * @param {readonly T[]} a sorted by `compare`
 * @param {readonly T[]} b sorted by `compare`
 * @param {Comparator<T>} [compare] defaults to numeric ascending
 * @returns {T[]}
 */
export function mergeSortedArrays(a, b, compare = /** @type {Comparator<T>} */ (ascending)) {
  const out = [];
  let i = 0;
  let j = 0;
  while (i < a.length && j < b.length) {
    // `<= 0` takes from the left on ties: stability.
    if (compare(a[i], b[j]) <= 0) out.push(a[i++]);
    else out.push(b[j++]);
  }
  // At most one of these loops runs: the other input is exhausted.
  while (i < a.length) out.push(a[i++]);
  while (j < b.length) out.push(b[j++]);
  return out;
}

/**
 * Merge sort: split in halves, sort each, merge.
 *
 * Time O(n log n) in every case. Space O(n). Stable.
 * Recursion depth is only log2(n), so it is safe for large inputs.
 * The input is never mutated.
 *
 * @template T
 * @param {readonly T[]} input
 * @param {Comparator<T>} [compare] defaults to numeric ascending
 * @returns {T[]} new sorted array
 */
export function mergeSort(input, compare = /** @type {Comparator<T>} */ (ascending)) {
  if (input.length <= 1) return [...input];
  const middle = Math.floor(input.length / 2);
  const left = mergeSort(input.slice(0, middle), compare);
  const right = mergeSort(input.slice(middle), compare);
  return mergeSortedArrays(left, right, compare);
}
