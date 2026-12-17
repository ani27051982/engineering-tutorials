/**
 * Shell sort.
 *
 * @module algorithms/sorting/shellsort/shell-sort
 *
 * @author Animesh Kumar Dubey
 */
import { ascending } from '../comparators.js';

/** @template T @typedef {import('../comparators.js').Comparator<T>} Comparator */

/**
 * Shell sort: insertion sort over elements `gap` apart, for shrinking gaps.
 *
 * Gap sequence: Shell's original `n/2, n/4, ..., 1` (integer halving). Large
 * gaps move far-away elements a long way in one step; by the time the gap is 1
 * the array is nearly sorted, and that last pass is a plain insertion sort,
 * which is what guarantees a correct result whatever happened before.
 * Better sequences (Knuth 1, 4, 13, 40, …; Ciura) give the same output faster.
 * The gapped moves jump elements over equal ones, so it is NOT stable.
 *
 * Time O(n^2) worst with Shell's gaps (around O(n^1.3) in practice).
 * Space O(1) beyond the copy. Not stable. The input is never mutated.
 *
 * @template T
 * @param {readonly T[]} input
 * @param {Comparator<T>} [compare] defaults to numeric ascending
 * @returns {T[]} new sorted array
 */
export function shellSort(input, compare = /** @type {Comparator<T>} */ (ascending)) {
  const a = [...input];
  for (let gap = a.length >> 1; gap > 0; gap >>= 1) {
    // Invariant: every "gap-chain" a[i], a[i+gap], a[i+2gap], ... left of `i` is sorted.
    for (let i = gap; i < a.length; i += 1) {
      const value = a[i];
      let j = i;
      while (j >= gap && compare(a[j - gap], value) > 0) {
        a[j] = a[j - gap];
        j -= gap;
      }
      a[j] = value;
    }
  }
  return a;
}
