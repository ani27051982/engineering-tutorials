// Package searching implements linear search, binary search and two worked
// examples of the "binary search on the answer" idea.
//
// Binary search needs the input sorted in ascending order. The functions do
// not check that (it would cost O(n) and defeat the purpose); on unsorted
// input their result is unspecified.
package searching

import (
	"cmp"
	"errors"
)

// ErrNegative is returned by IntSqrt for a negative input.
var ErrNegative = errors.New("negative input")

// LinearSearch returns the index of the first element equal to target, or -1.
// It works on unsorted input.
//
// Complexity: O(n) time, O(1) space.
func LinearSearch[T comparable](xs []T, target T) int {
	for i, x := range xs {
		if x == target {
			return i
		}
	}
	return -1
}

// LowerBound returns the first index i with xs[i] >= target, or len(xs) if
// every element is smaller. It is the insertion point that keeps xs sorted.
//
// Complexity: O(log n) time, O(1) space.
func LowerBound[T cmp.Ordered](xs []T, target T) int {
	// Half-open search range [lo, hi). Invariant: every index < lo holds a
	// value < target, and every index >= hi holds a value >= target.
	lo, hi := 0, len(xs)
	for lo < hi {
		// lo + (hi-lo)/2 instead of (lo+hi)/2: the sum can overflow in
		// languages with fixed-width ints, a famous long-lived bug.
		mid := lo + (hi-lo)/2
		if xs[mid] < target {
			lo = mid + 1
		} else {
			hi = mid
		}
	}
	return lo
}

// BinarySearch returns the LEFTMOST index of target in the sorted slice xs,
// or -1 if it is absent.
//
// Building on LowerBound (instead of stopping at the first match) is what
// guarantees the leftmost index when target appears several times.
//
// Complexity: O(log n) time, O(1) space.
func BinarySearch[T cmp.Ordered](xs []T, target T) int {
	i := LowerBound(xs, target)
	if i < len(xs) && xs[i] == target {
		return i
	}
	return -1
}

// SearchRotated finds target in a sorted slice of DISTINCT values that has
// been rotated (for example [4 5 6 7 0 1 2]) and returns its index, or -1.
//
// At every step at least one half of [lo, hi] is sorted; checking whether the
// target lies inside that sorted half tells us which half to keep.
//
// Complexity: O(log n) time, O(1) space.
func SearchRotated[T cmp.Ordered](xs []T, target T) int {
	lo, hi := 0, len(xs)-1
	for lo <= hi {
		mid := lo + (hi-lo)/2
		switch {
		case xs[mid] == target:
			return mid
		case xs[lo] <= xs[mid]: // left half xs[lo..mid] is sorted
			if xs[lo] <= target && target < xs[mid] {
				hi = mid - 1
			} else {
				lo = mid + 1
			}
		default: // right half xs[mid..hi] is sorted
			if xs[mid] < target && target <= xs[hi] {
				lo = mid + 1
			} else {
				hi = mid - 1
			}
		}
	}
	return -1
}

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
