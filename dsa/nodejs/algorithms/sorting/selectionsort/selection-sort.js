/**
 * Selection sort.
 *
 * @module algorithms/sorting/selectionsort/selection-sort
 *
 * @author Animesh Kumar Dubey
 */
import { ascending } from '../comparators.js';

/** @template T @typedef {import('../comparators.js').Comparator<T>} Comparator */

/**
 * Selection sort: find the minimum of the unsorted suffix and swap it to the
 * front of that suffix.
 *
 * Invariant: at the start of iteration i, `a[0..i-1]` holds the i smallest
 * elements in their final order. Ties keep the FIRST minimum (strict `<`), but
 * the long-distance swap can still jump an element over an equal one, so the
 * sort is NOT stable (`[2a, 2b, 1]` → `[1, 2b, 2a]`).
 * It does at most n - 1 swaps, which matters only when writes are expensive.
 *
 * Time O(n^2) in every case (it never notices sorted input).
 * Space O(1) beyond the copy. Not stable. The input is never mutated.
 *
 * @template T
 * @param {readonly T[]} input
 * @param {Comparator<T>} [compare] defaults to numeric ascending
 * @returns {T[]} new sorted array
 */
export function selectionSort(input, compare = /** @type {Comparator<T>} */ (ascending)) {
  const a = [...input];
  for (let i = 0; i < a.length - 1; i += 1) {
    let smallest = i;
    for (let j = i + 1; j < a.length; j += 1) {
      if (compare(a[j], a[smallest]) < 0) smallest = j;
    }
    if (smallest !== i) [a[i], a[smallest]] = [a[smallest], a[i]];
  }
  return a;
}
