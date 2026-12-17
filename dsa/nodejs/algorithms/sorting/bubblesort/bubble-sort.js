/**
 * Bubble sort.
 *
 * @module algorithms/sorting/bubblesort/bubble-sort
 *
 * @author Animesh Kumar Dubey
 */
import { ascending } from '../comparators.js';

/** @template T @typedef {import('../comparators.js').Comparator<T>} Comparator */

/**
 * Bubble sort: sweep left to right swapping adjacent out-of-order neighbours,
 * so the largest remaining element "bubbles" to the end of each pass.
 *
 * Invariant: after pass p the p largest elements sit in their final places, so
 * each pass stops one position earlier. A pass with no swap proves the array is
 * sorted and ends the sort early, which is what makes the best case O(n).
 * Swapping only on a STRICT `compare > 0` leaves equal neighbours in place: stable.
 *
 * Time O(n^2) worst/average, O(n) best (one pass over sorted input).
 * Space O(1) beyond the copy. Stable. The input is never mutated.
 *
 * @template T
 * @param {readonly T[]} input
 * @param {Comparator<T>} [compare] defaults to numeric ascending
 * @returns {T[]} new sorted array
 */
export function bubbleSort(input, compare = /** @type {Comparator<T>} */ (ascending)) {
  const a = [...input];
  for (let end = a.length - 1; end > 0; end -= 1) {
    let swapped = false;
    for (let i = 0; i < end; i += 1) {
      if (compare(a[i], a[i + 1]) > 0) {
        [a[i], a[i + 1]] = [a[i + 1], a[i]];
        swapped = true;
      }
    }
    if (!swapped) break; // nothing moved: every neighbour pair is in order
  }
  return a;
}
