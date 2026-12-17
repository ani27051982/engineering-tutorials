// Package exponentialsearch implements exponential (galloping, doubling)
// search on a sorted slice.
//
// Author: Animesh Kumar Dubey
package exponentialsearch

import "cmp"

// ExponentialSearch returns the index of the LEFTMOST element equal to target
// in the ascending slice xs, or -1 if target is absent.
//
// Phase 1 doubles bound = 1, 2, 4, ... while xs[bound] < target. When it
// stops, every index below bound/2 was passed over, so it holds a value
// < target, and either bound >= n or xs[bound] >= target.
// Phase 2 runs a lower-bound binary search on the half-open range
// [bound/2, min(bound, n-1) + 1), which therefore contains the leftmost copy
// if there is one. Index 0 is covered because the first range starts at 0.
//
// The cost depends on where the answer is, not on n: it suits very long (or
// unbounded) sorted sequences when the target is near the front.
//
// Complexity: O(log i) comparisons, where i is the answer's position (or n);
// O(1) extra space.
func ExponentialSearch[T cmp.Ordered](xs []T, target T) int {
	n := len(xs)
	if n == 0 {
		return -1
	}
	bound := 1
	for bound < n && xs[bound] < target {
		bound *= 2
	}
	lo, hi := bound/2, min(bound, n-1)+1 // search [lo, hi)
	for lo < hi {
		mid := lo + (hi-lo)/2
		if xs[mid] < target {
			lo = mid + 1
		} else {
			hi = mid
		}
	}
	if lo < n && xs[lo] == target {
		return lo
	}
	return -1
}
