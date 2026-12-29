// Package interpolationsearch implements interpolation search on a sorted
// slice of integers.
//
// Author: Animesh Kumar Dubey
package interpolationsearch

import "math/bits"

// InterpolationSearch returns the index of the LEFTMOST element equal to
// target in the ascending slice xs, or -1 if target is absent.
//
// Instead of probing the middle like binary search, it guesses where target
// should be from the values at the ends of the range, the way you open a
// phone book near "S" for "Smith":
//
//	pos = lo + (target - xs[lo]) * (hi - lo) / (xs[hi] - xs[lo])
//
// The loop only runs while xs[lo] <= target <= xs[hi], so the numerator is
// >= 0 and the denominator > 0: integer division then rounds down in every
// language. If xs[lo] == xs[hi], the whole range holds one value, which must
// be target, so it probes lo instead of dividing by zero. After a hit it
// steps left over equal values to return the leftmost copy.
//
// The product (target - xs[lo]) * (hi - lo) does not fit in 64 bits when the
// values are spread wider than about 2^63 / n, so probe computes it in 128 bits.
//
// Complexity: O(log log n) probes expected on uniformly spread values, O(n)
// worst case (for example exponentially growing values); stepping left over
// duplicates adds O(number of copies). O(1) extra space.
func InterpolationSearch(xs []int, target int) int {
	lo, hi := 0, len(xs)-1
	// Invariant: if target is present, one copy lies in xs[lo..hi].
	for lo <= hi && xs[lo] <= target && target <= xs[hi] {
		pos := lo
		if xs[hi] != xs[lo] {
			pos = probe(xs, lo, hi, target)
		}
		switch {
		case xs[pos] == target:
			for pos > 0 && xs[pos-1] == target { // equal values are contiguous
				pos--
			}
			return pos
		case xs[pos] < target:
			lo = pos + 1
		default:
			hi = pos - 1
		}
	}
	return -1
}

// probe returns lo + (target - xs[lo]) * (hi - lo) / (xs[hi] - xs[lo]) for
// xs[lo] <= target <= xs[hi] and xs[lo] < xs[hi], exactly for every int.
// Differences are taken in uint64, where the span of any two ints fits;
// bits.Mul64 gives the 128-bit product and bits.Div64 divides it.
func probe(xs []int, lo, hi, target int) int {
	offset := uint64(target) - uint64(xs[lo])
	span := uint64(xs[hi]) - uint64(xs[lo])
	high, low := bits.Mul64(offset, uint64(hi-lo))
	step, _ := bits.Div64(high, low, span)
	return lo + int(step)
}
