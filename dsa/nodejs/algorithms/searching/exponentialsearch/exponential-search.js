/**
 * Exponential (galloping) search on a sorted array.
 *
 * @module algorithms/searching/exponentialsearch/exponential-search
 *
 * @author Animesh Kumar Dubey
 */
/**
 * Exponential search: double a bound (1, 2, 4, 8, …) while `sorted[bound] < target`,
 * then binary-search the last doubling step.
 *
 * When the doubling stops, every index below `bound / 2` was passed over with a
 * value `< target`, and either `bound >= n` or `sorted[bound] >= target`. So the
 * leftmost copy, if any, is in `[bound / 2, min(bound, n - 1)]`: a lower bound
 * over that half-open range `[bound/2, min(bound, n-1) + 1)` finds it.
 * Starting at `bound = 1` (not 0) is fine because index 0 stays inside the
 * final range when the loop does not run.
 *
 * Its cost depends on the answer's POSITION i, not on n, which makes it the
 * right tool for huge or unbounded sorted sequences when the target is near
 * the front (Timsort's galloping mode uses the same idea).
 *
 * Time O(log i), i = position of the answer. Space O(1).
 * @param {readonly number[]} sorted ascending array (duplicates allowed)
 * @param {number} target
 * @returns {number} LEFTMOST index of `target`, or -1
 */
export function exponentialSearch(sorted, target) {
  const n = sorted.length;
  if (n === 0) return -1;
  let bound = 1;
  while (bound < n && sorted[bound] < target) bound *= 2;
  // Lower bound over the half-open range [bound/2, min(bound, n-1) + 1), the same
  // loop as binarysearch's lowerBound but on a sub-range (no slice, so O(1) space).
  let lo = bound >>> 1;
  let hi = Math.min(bound, n - 1) + 1;
  while (lo < hi) {
    const mid = (lo + hi) >>> 1;
    if (sorted[mid] < target) lo = mid + 1;
    else hi = mid;
  }
  return lo < n && sorted[lo] === target ? lo : -1;
}
