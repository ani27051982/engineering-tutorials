// Package jumpsearch implements jump search on a sorted slice.
//
// Author: Animesh Kumar Dubey
package jumpsearch

import "cmp"

// JumpSearch returns the index of the LEFTMOST element equal to target in the
// ascending slice xs, or -1 if target is absent.
//
// It jumps ahead in blocks of step = floor(sqrt(n)) while the LAST element of
// the current block is still smaller than target, then scans that one block
// from its start. Every skipped block ends below target, so the first block
// whose last element is >= target is the only one that can hold the leftmost
// copy; that is why the scan from its start finds the leftmost index. The
// scan stops early at the first element greater than target.
//
// The block size balances the two phases: about n/step jumps plus at most
// step scanned elements is smallest when step = sqrt(n). The square root is
// computed with integers (isqrt), so there is no float rounding.
//
// Complexity: O(sqrt n) comparisons, O(1) extra space.
func JumpSearch[T cmp.Ordered](xs []T, target T) int {
	n := len(xs)
	if n == 0 {
		return -1
	}
	step := isqrt(n) // >= 1 because n >= 1
	prev, end := 0, step
	// Invariant: every element before prev is < target.
	for end < n && xs[end-1] < target {
		prev, end = end, end+step
	}
	for i := prev; i < min(end, n); i++ {
		if xs[i] == target {
			return i
		}
		if xs[i] > target {
			return -1 // sorted: target cannot appear further right
		}
	}
	return -1
}

// isqrt returns floor(sqrt(n)) for n >= 0 by integer binary search.
func isqrt(n int) int {
	lo, hi := 0, n
	for lo < hi {
		mid := lo + (hi-lo+1)/2
		if mid <= n/mid { // mid*mid <= n without overflow
			lo = mid
		} else {
			hi = mid - 1
		}
	}
	return lo
}
