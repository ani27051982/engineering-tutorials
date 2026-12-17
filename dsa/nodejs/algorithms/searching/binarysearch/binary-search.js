/**
 * Binary search on sorted arrays: leftmost match, lower bound, and the
 * "search in a rotated sorted array" variant.
 *
 * Every search on a plain sorted array here uses the half-open interval
 * `[lo, hi)` and the loop condition `lo < hi`. Sticking to ONE convention is
 * the best defence against the infamous off-by-one bugs.
 *
 * @module algorithms/searching/binarysearch/binary-search
 *
 * @author Animesh Kumar Dubey
 */

/**
 * First index `i` with `array[i] >= target` (or `array.length` if none).
 * Also the position where `target` could be inserted keeping the array sorted.
 * Time O(log n), space O(1).
 * @param {readonly number[]} sorted ascending array
 * @param {number} target
 * @returns {number} in `0 .. array.length`
 */
export function lowerBound(sorted, target) {
  let lo = 0;
  let hi = sorted.length;
  // Invariant: everything left of lo is < target, everything from hi on is >= target.
  while (lo < hi) {
    // `>>> 1` floors like Math.floor for non-negative numbers; JS has no int overflow here.
    const mid = (lo + hi) >>> 1;
    if (sorted[mid] < target) {
      lo = mid + 1;
    } else {
      hi = mid;
    }
  }
  return lo;
}

/**
 * Binary search returning the LEFTMOST index of `target`.
 * A "stop as soon as you hit it" binary search may return any of several equal
 * elements; building on {@link lowerBound} makes the answer deterministic.
 * Time O(log n), space O(1).
 * @param {readonly number[]} sorted ascending array
 * @param {number} target
 * @returns {number} leftmost index, or -1 if absent
 */
export function binarySearch(sorted, target) {
  const index = lowerBound(sorted, target);
  return index < sorted.length && sorted[index] === target ? index : -1;
}

/**
 * Searches a sorted array of DISTINCT numbers that was rotated at an unknown
 * pivot, e.g. `[4, 5, 6, 7, 0, 1, 2]`. At every step at least one half is
 * properly sorted; we check whether the target lies in that half.
 * Time O(log n), space O(1).
 * @param {readonly number[]} rotated
 * @param {number} target
 * @returns {number} index, or -1 if absent
 */
export function searchRotated(rotated, target) {
  let lo = 0;
  let hi = rotated.length - 1; // closed interval here: the halves are compared by their ends
  while (lo <= hi) {
    const mid = (lo + hi) >>> 1;
    if (rotated[mid] === target) return mid;
    if (rotated[lo] <= rotated[mid]) {
      // Left half [lo..mid] is sorted.
      if (rotated[lo] <= target && target < rotated[mid]) hi = mid - 1;
      else lo = mid + 1;
    } else if (rotated[mid] < target && target <= rotated[hi]) {
      // Right half [mid..hi] is sorted and contains the target.
      lo = mid + 1;
    } else {
      hi = mid - 1;
    }
  }
  return -1;
}
