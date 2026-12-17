/**
 * Quick sort with a median-of-three pivot and a three-way partition.
 *
 * @module algorithms/sorting/quicksort/quick-sort
 *
 * @author Animesh Kumar Dubey
 */
import { ascending } from '../comparators.js';

/** @template T @typedef {import('../comparators.js').Comparator<T>} Comparator */

/**
 * Quick sort with a median-of-three pivot and a three-way partition.
 *
 * Time O(n log n) average, O(n^2) worst (very unlikely with median-of-three).
 * Space O(log n) extra: we recurse only into the SMALLER part and loop over the
 * larger one, so the call depth never exceeds log2(n) even in the worst case.
 * Not stable. The input is never mutated (we sort a copy).
 *
 * Two guards against well-known failures:
 * - median-of-three: a "first element" pivot is O(n^2) and recurses n deep on
 *   sorted input (10 000 sorted numbers would overflow the stack);
 * - three-way partition (< pivot, == pivot, > pivot): with many duplicates a
 *   two-way partition degrades to O(n^2); here all equal keys are done at once.
 *
 * @template T
 * @param {readonly T[]} input
 * @param {Comparator<T>} [compare] defaults to numeric ascending
 * @returns {T[]} new sorted array
 */
export function quickSort(input, compare = /** @type {Comparator<T>} */ (ascending)) {
  const a = [...input];
  quickSortRange(a, 0, a.length - 1, compare);
  return a;
}

/**
 * Sorts `a[lo..hi]` (inclusive) in place.
 * @template T
 * @param {T[]} a
 * @param {number} lo
 * @param {number} hi
 * @param {Comparator<T>} compare
 */
function quickSortRange(a, lo, hi, compare) {
  while (lo < hi) {
    const pivot = medianOfThree(a[lo], a[lo + ((hi - lo) >> 1)], a[hi], compare);

    // Dutch national flag partition. Invariant during the loop:
    //   a[lo..lt-1] < pivot, a[lt..i-1] == pivot, a[gt+1..hi] > pivot, a[i..gt] unknown.
    let lt = lo;
    let i = lo;
    let gt = hi;
    while (i <= gt) {
      const order = compare(a[i], pivot);
      if (order < 0) {
        swap(a, lt, i);
        lt += 1;
        i += 1;
      } else if (order > 0) {
        swap(a, i, gt);
        gt -= 1;
      } else {
        i += 1;
      }
    }

    // Recurse into the smaller side, iterate on the larger one (tail-call elimination by hand).
    if (lt - lo < hi - gt) {
      quickSortRange(a, lo, lt - 1, compare);
      lo = gt + 1;
    } else {
      quickSortRange(a, gt + 1, hi, compare);
      hi = lt - 1;
    }
  }
}

/**
 * Middle value of three according to `compare`.
 * @template T
 * @param {T} x
 * @param {T} y
 * @param {T} z
 * @param {Comparator<T>} compare
 * @returns {T}
 */
function medianOfThree(x, y, z, compare) {
  if (compare(x, y) > 0) [x, y] = [y, x];
  if (compare(y, z) > 0) [y, z] = [z, y];
  if (compare(x, y) > 0) [x, y] = [y, x];
  return y;
}

/**
 * @param {unknown[]} a
 * @param {number} i
 * @param {number} j
 */
function swap(a, i, j) {
  const tmp = a[i];
  a[i] = a[j];
  a[j] = tmp;
}
