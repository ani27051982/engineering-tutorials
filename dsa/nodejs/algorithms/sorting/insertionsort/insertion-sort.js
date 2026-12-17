/**
 * Insertion sort.
 *
 * @module algorithms/sorting/insertionsort/insertion-sort
 *
 * @author Animesh Kumar Dubey
 */
import { ascending } from '../comparators.js';

/** @template T @typedef {import('../comparators.js').Comparator<T>} Comparator */

/**
 * Insertion sort: grow a sorted prefix one element at a time.
 *
 * Time O(n^2) worst/average, O(n) on already-sorted input. Space O(n) for the copy.
 * Stable. Excellent for tiny or nearly-sorted arrays. The input is never mutated.
 *
 * @template T
 * @param {readonly T[]} input
 * @param {Comparator<T>} [compare] defaults to numeric ascending
 * @returns {T[]} new sorted array
 */
export function insertionSort(input, compare = /** @type {Comparator<T>} */ (ascending)) {
  const a = [...input];
  // Invariant: a[0..i-1] is sorted at the start of every outer iteration.
  for (let i = 1; i < a.length; i += 1) {
    const value = a[i];
    let j = i - 1;
    // Shift larger elements right; `> 0` (not `>= 0`) keeps equal elements in order (stability).
    while (j >= 0 && compare(a[j], value) > 0) {
      a[j + 1] = a[j];
      j -= 1;
    }
    a[j + 1] = value;
  }
  return a;
}
