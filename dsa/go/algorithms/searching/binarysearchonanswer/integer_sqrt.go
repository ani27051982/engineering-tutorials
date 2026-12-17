// Package binarysearchonanswer shows "binary search on the answer": instead
// of searching a slice, search a range of candidate answers for the point
// where a yes/no predicate flips. Worked examples: the integer square root
// (IntSqrt), the smallest ship capacity that delivers packages in order within
// a number of days (ShipWithinDays) and the slowest eating speed that finishes
// all piles in time (MinEatingSpeed).
//
// Author: Animesh Kumar Dubey
package binarysearchonanswer

import "errors"

// ErrNegative is returned by IntSqrt for a negative input.
var ErrNegative = errors.New("negative input")

// IntSqrt returns floor(sqrt(n)) using binary search on the answer: the
// predicate "r*r <= n" is true for small r and false for large r, so we
// search for the last r where it holds.
//
// Complexity: O(log n) time, O(1) space.
func IntSqrt(n int) (int, error) {
	if n < 0 {
		return 0, ErrNegative
	}
	// The answer lies in [0, hi]. Capping hi at 3037000499 (floor of
	// sqrt(MaxInt64)) keeps mid*mid from overflowing int64.
	lo, hi := 0, min(n, 3037000499)
	// Invariant: lo*lo <= n, and every r > hi has r*r > n.
	for lo < hi {
		mid := lo + (hi-lo+1)/2 // round up so lo = mid always makes progress
		if mid*mid <= n {
			lo = mid
		} else {
			hi = mid - 1
		}
	}
	return lo, nil
}
