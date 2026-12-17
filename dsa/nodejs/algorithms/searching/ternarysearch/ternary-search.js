/**
 * Ternary search for the peak of a unimodal array.
 *
 * @module algorithms/searching/ternarysearch/ternary-search
 *
 * @author Animesh Kumar Dubey
 */

/**
 * Index of the maximum of a STRICTLY unimodal array: strictly increasing, then
 * strictly decreasing (either part may be empty, so a strictly monotone array
 * qualifies).
 *
 * While more than three elements remain, compare the two third-points
 * `m1 = lo + (hi - lo) / 3` and `m2 = hi - (hi - lo) / 3` (integer division):
 * - `a[m1] < a[m2]`: m1 is on the rising slope, so the peak is right of m1 → `lo = m1 + 1`;
 * - otherwise m2 is on the falling slope (or both straddle the peak when equal)
 *   → `hi = m2 - 1`.
 * Each step discards about a third of the range. Finally scan the last <= 3
 * elements and return the first index of the largest.
 *
 * Precondition: no plateaus. With equal neighbours away from the peak the
 * comparison cannot tell the sides apart and a non-maximum may come back
 * (`[0,0,0,0,0,0,0,9,0]` gives 0). Deterministic, but garbage in, garbage out.
 * For a peak in UNsorted-looking data, binary search on the slope
 * (`a[mid] < a[mid + 1]`) is simpler and needs fewer comparisons.
 *
 * Time O(log n) comparisons (log base 3/2 of n iterations), space O(1).
 * @param {readonly number[]} unimodal
 * @returns {number} index of the maximum
 * @throws {RangeError} if the array is empty
 */
export function ternarySearch(unimodal) {
  if (unimodal.length === 0) throw new RangeError('ternarySearch needs a non-empty array');
  let lo = 0;
  let hi = unimodal.length - 1;
  while (hi - lo > 2) {
    const third = Math.floor((hi - lo) / 3);
    const m1 = lo + third;
    const m2 = hi - third;
    if (unimodal[m1] < unimodal[m2]) lo = m1 + 1;
    else hi = m2 - 1;
  }
  let best = lo;
  for (let i = lo + 1; i <= hi; i += 1) if (unimodal[i] > unimodal[best]) best = i;
  return best;
}
