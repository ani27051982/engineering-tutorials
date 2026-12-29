// Package maxsumsubarray finds the largest sum of k consecutive elements
// with a fixed-size sliding window.
//
// Author: Animesh Kumar Dubey
package maxsumsubarray

import (
	"errors"
	"fmt"
)

// ErrWindowOutOfRange is returned (wrapped) unless 1 <= k <= len(nums).
var ErrWindowOutOfRange = errors.New("k must be between 1 and len(nums)")

// MaxSumSubarray returns the largest sum of a window of exactly k
// consecutive elements. Negative numbers are fine.
//
// Instead of summing every window from scratch (O(n*k)), keep the sum of the
// current window and slide it one step: add the element that enters on the
// right, subtract the one that leaves on the left. The best starts as the
// FIRST window's sum, not 0, so an all-negative input gives a negative
// answer.
//
// Sums are kept in int (64-bit), so they wrap around for numbers near its limits.
//
// Complexity: O(n) time, O(1) extra space.
func MaxSumSubarray(nums []int, k int) (int, error) {
	if k < 1 || k > len(nums) {
		return 0, fmt.Errorf("%w: k = %d, len = %d", ErrWindowOutOfRange, k, len(nums))
	}
	window := 0
	for _, x := range nums[:k] {
		window += x
	}
	best := window
	for i := k; i < len(nums); i++ { // i is the entering index; i-k leaves
		window += nums[i] - nums[i-k]
		best = max(best, window)
	}
	return best, nil
}
