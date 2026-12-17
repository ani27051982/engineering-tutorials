/**
 * Longest strictly increasing subsequence (LIS): its length by patience sorting,
 * and one canonical subsequence by a right-to-left DP.
 *
 * @module algorithms/dynamicprogramming/longestincreasingsubsequence/longest-increasing-subsequence
 *
 * @author Animesh Kumar Dubey
 */

/**
 * Index of the first element of the ascending array `tails` that is `>= x`
 * (lower bound, Python's `bisect_left`). Returns `tails.length` if none.
 * @param {readonly number[]} tails ascending
 * @param {number} x
 * @returns {number}
 */
function lowerBound(tails, x) {
  let lo = 0;
  let hi = tails.length;
  while (lo < hi) {
    const mid = (lo + hi) >>> 1;
    if (tails[mid] < x) lo = mid + 1;
    else hi = mid;
  }
  return lo;
}

/**
 * Length of the longest **strictly** increasing subsequence, by patience sorting.
 *
 * Invariant: `tails[k]` is the smallest possible last value of a strictly increasing
 * subsequence of length `k + 1` seen so far, so `tails` is itself strictly increasing.
 * Each value `x` replaces the first tail `>= x` (lower bound), or extends `tails` when
 * every tail is smaller. Using the lower bound (not the upper bound) is what makes the
 * subsequence *strictly* increasing: an equal value replaces a tail instead of extending.
 *
 * The textbook O(n^2) DP (`len[i] = 1 + max(len[j]) for j < i, nums[j] < nums[i]`) gives the
 * same answer; see {@link lisSequence}.
 *
 * Time O(n log n), space O(n).
 * @param {readonly number[]} nums
 * @returns {number} 0 for an empty array
 */
export function lisLength(nums) {
  /** @type {number[]} */
  const tails = [];
  for (const x of nums) {
    const k = lowerBound(tails, x);
    tails[k] = x; // k === tails.length appends, otherwise it lowers an existing tail
  }
  return tails.length;
}

/**
 * The **canonical** longest strictly increasing subsequence: among all longest ones,
 * the one whose list of indices is lexicographically smallest.
 *
 * 1. `best[i]` = length of the longest strictly increasing subsequence that STARTS at `i`,
 *    computed right to left: `best[i] = 1 + max(best[j])` over `j > i` with `nums[j] > nums[i]`.
 * 2. Walk left to right, needing `need = max(best)` more values: take `nums[i]` when
 *    `best[i] === need` and it is bigger than the last value taken. Taking the earliest such
 *    index each time yields the lexicographically smallest index list.
 *
 * (Reconstructing from the patience piles gives a different, equally long subsequence.)
 *
 * Time O(n^2), space O(n). Does not mutate `nums`.
 * @param {readonly number[]} nums
 * @returns {number[]} the subsequence's values; `[]` for an empty array
 */
export function lisSequence(nums) {
  const n = nums.length;
  const best = new Array(n).fill(1);
  for (let i = n - 1; i >= 0; i -= 1) {
    for (let j = i + 1; j < n; j += 1) {
      if (nums[j] > nums[i] && best[j] + 1 > best[i]) best[i] = best[j] + 1;
    }
  }
  let need = best.reduce((max, len) => Math.max(max, len), 0); // 0 for an empty array
  /** @type {number[]} */
  const out = [];
  for (let i = 0; i < n && need > 0; i += 1) {
    if (best[i] === need && (out.length === 0 || nums[i] > out[out.length - 1])) {
      out.push(nums[i]);
      need -= 1;
    }
  }
  return out;
}
