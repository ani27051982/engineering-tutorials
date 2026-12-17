// Package longestincreasingsubsequence finds the longest STRICTLY increasing
// subsequence (LIS) of a slice: its length in O(n log n) with patience
// sorting, and one canonical subsequence in O(n^2) with a classic DP.
//
// A subsequence keeps the original order but may skip elements:
// [2, 5, 7, 101] is a subsequence of [10, 9, 2, 5, 3, 7, 101, 18].
//
// Author: Animesh Kumar Dubey
package longestincreasingsubsequence

import "sort"

// LISLength returns the length of the longest strictly increasing
// subsequence of nums; 0 for an empty slice.
//
// Patience sorting: tails[k] is the smallest value that can end an increasing
// subsequence of length k+1 seen so far. tails is always strictly increasing,
// so each new value x is placed with a binary search for the first tail >= x
// (a lower bound):
//   - no such tail: x extends the longest subsequence, append it;
//   - otherwise: x becomes a smaller (better) tail for that length.
//
// The lower bound (not the upper bound) is what makes the subsequence
// STRICT: an x equal to a tail replaces it instead of extending past it, so
// [7, 7, 7] has length 1. len(tails) is the answer, but tails itself is
// usually not a valid subsequence; use LISSequence for that.
//
// The textbook O(n^2) alternative is dp[i] = 1 + max(dp[j]) over j < i with
// nums[j] < nums[i]; LISSequence uses the mirror image of it.
//
// Complexity: O(n log n) time, O(n) space.
func LISLength(nums []int) int {
	tails := make([]int, 0, len(nums))
	for _, x := range nums {
		k := sort.SearchInts(tails, x) // first index with tails[k] >= x
		if k == len(tails) {
			tails = append(tails, x)
		} else {
			tails[k] = x
		}
	}
	return len(tails)
}

// LISSequence returns the canonical longest strictly increasing subsequence:
// among all of them, the one whose list of INDICES is lexicographically
// smallest. The result is a new, non-nil slice; nums is not modified.
//
//  1. best[i] = length of the longest strictly increasing subsequence that
//     STARTS at i, computed right to left:
//     best[i] = 1 + max(best[j] for j > i with nums[j] > nums[i]), or 1.
//  2. need = max(best). Scan i = 0..n-1 and take nums[i] when best[i] == need
//     and it is larger than the last value taken; then need--. Taking the
//     earliest index that can still finish a longest subsequence at every
//     step gives the lexicographically smallest index list.
//
// Reconstructing from the patience-sorting piles is also valid but returns a
// different LIS ([2, 3, 7, 18] instead of [2, 5, 7, 101] for
// [10, 9, 2, 5, 3, 7, 101, 18]), which is why this function does not use it.
//
// Complexity: O(n^2) time, O(n) space.
func LISSequence(nums []int) []int {
	n := len(nums)
	best := make([]int, n)
	need := 0
	for i := n - 1; i >= 0; i-- {
		best[i] = 1
		for j := i + 1; j < n; j++ {
			if nums[j] > nums[i] && best[j]+1 > best[i] {
				best[i] = best[j] + 1
			}
		}
		need = max(need, best[i])
	}
	out := make([]int, 0, need)
	for i := 0; i < n && need > 0; i++ {
		if best[i] == need && (len(out) == 0 || nums[i] > out[len(out)-1]) {
			out = append(out, nums[i])
			need--
		}
	}
	return out
}
