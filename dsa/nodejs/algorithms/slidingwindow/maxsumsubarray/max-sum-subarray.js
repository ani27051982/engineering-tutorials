/**
 * Maximum sum of a window of exactly k consecutive elements (fixed-size sliding window).
 *
 * @module algorithms/slidingwindow/maxsumsubarray/max-sum-subarray
 *
 * @author Animesh Kumar Dubey
 */

/**
 * Largest sum over all windows of exactly `k` consecutive elements. Negative values are fine.
 *
 * Sum the first window once; then slide one step at a time: add the entering element
 * `nums[i]` and subtract the leaving one `nums[i - k]`. Invariant: after step `i`, `window`
 * is the sum of `nums[i-k+1..i]`. `best` starts at the first window's sum (not 0), so an
 * all-negative array still gets a negative answer.
 *
 * Time O(n), space O(1).
 * @param {readonly number[]} nums
 * @param {number} k window size, `1 <= k <= nums.length`
 * @returns {number}
 * @throws {RangeError} if `k` is not an integer in `[1, nums.length]` (so `[]` always throws)
 */
export function maxSumSubarray(nums, k) {
  if (!Number.isInteger(k) || k < 1 || k > nums.length) {
    throw new RangeError(`k must be an integer in [1, ${nums.length}], got ${k}`);
  }
  let window = 0;
  for (let i = 0; i < k; i += 1) window += nums[i];
  let best = window;
  for (let i = k; i < nums.length; i += 1) { // `<` length: the last window ends at n - 1
    window += nums[i] - nums[i - k];
    if (window > best) best = window;
  }
  return best;
}
