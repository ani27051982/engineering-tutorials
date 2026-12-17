// Package ternarysearch implements ternary search for the peak of a strictly
// unimodal slice.
//
// Author: Animesh Kumar Dubey
package ternarysearch

import (
	"cmp"
	"errors"
)

// ErrEmpty is returned when the slice has no elements, so it has no maximum.
var ErrEmpty = errors.New("ternary search of an empty slice")

// TernarySearch returns the index of the maximum of xs, which must be
// strictly unimodal: strictly increasing, then strictly decreasing (either
// part may be empty, so a strictly monotone slice qualifies).
//
// While the range [lo, hi] has more than three elements, it compares the two
// third-points m1 = lo + (hi-lo)/3 and m2 = hi - (hi-lo)/3:
//
//   - xs[m1] < xs[m2]: m1 is on the rising slope, so the peak is right of m1
//     (lo = m1 + 1);
//   - otherwise m2 is on the falling slope (or m1 and m2 straddle the peak
//     with equal values), so the peak is left of m2 (hi = m2 - 1).
//
// Each step discards about a third of the range. The last <= 3 elements are
// scanned and the first index of the largest one is returned.
//
// Plateaus (equal neighbours) break the precondition: the comparison then
// cannot tell which side the peak is on, and the result may not be the
// maximum (for example [0,0,0,0,0,0,0,9,0] returns 0). The function stays
// deterministic but does not detect this.
//
// Errors: ErrEmpty for an empty slice.
//
// Complexity: O(log n) comparisons (log base 3/2), O(1) extra space.
func TernarySearch[T cmp.Ordered](xs []T) (int, error) {
	if len(xs) == 0 {
		return 0, ErrEmpty
	}
	lo, hi := 0, len(xs)-1
	// Invariant: the peak index lies in [lo, hi].
	for hi-lo > 2 {
		m1 := lo + (hi-lo)/3
		m2 := hi - (hi-lo)/3
		if xs[m1] < xs[m2] {
			lo = m1 + 1
		} else {
			hi = m2 - 1
		}
	}
	best := lo
	for i := lo + 1; i <= hi; i++ {
		if xs[i] > xs[best] {
			best = i
		}
	}
	return best, nil
}
