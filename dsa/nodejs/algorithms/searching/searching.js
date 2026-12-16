/**
 * Searching in arrays: linear scan, binary search and two classic
 * "binary search on something other than a plain sorted array" examples.
 *
 * Every binary search here uses the half-open interval `[lo, hi)` and the
 * loop condition `lo < hi`. Sticking to ONE convention is the best defence
 * against the infamous off-by-one bugs.
 *
 * @module algorithms/searching/searching
 */

/**
 * Index of the first element strictly equal to `target`. Works on unsorted data.
 * Time O(n), space O(1).
 * @template T
 * @param {readonly T[]} array
 * @param {T} target
 * @returns {number} index, or -1 if absent
 */
export function linearSearch(array, target) {
  for (let i = 0; i < array.length; i += 1) {
    if (array[i] === target) return i;
  }
  return -1;
}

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

/**
 * Floor of the square root of a non-negative integer, by "binary search on the
 * answer": the predicate `k * k <= n` is true for small k and false for large k,
 * and we look for the last k where it holds.
 * Time O(log n), space O(1).
 * @param {number} n non-negative safe integer
 * @returns {number} largest k with k*k <= n
 * @throws {RangeError} if `n` is negative or not a safe integer
 */
export function integerSqrt(n) {
  if (!Number.isSafeInteger(n) || n < 0) throw new RangeError(`integerSqrt needs a non-negative safe integer, got ${n}`);
  // Search the first k in [0, n+1) with k*k > n; the answer is k - 1.
  // The answer never exceeds floor(sqrt(2^53 - 1)) = 94906265, so capping hi
  // keeps every mid*mid below 2^54, where it is still an exact (even) integer.
  let lo = 0;
  let hi = Math.min(n, 94906266) + 1;
  while (lo < hi) {
    const mid = (lo + hi) >>> 1;
    if (mid * mid <= n) lo = mid + 1;
    else hi = mid;
  }
  return lo - 1;
}
