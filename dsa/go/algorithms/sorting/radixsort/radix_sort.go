// Package radixsort implements least-significant-digit (LSD) radix sort for
// integers, in base 10.
//
// Like every sort in this repo it returns a NEW sorted slice and never
// modifies its input.
//
// Author: Animesh Kumar Dubey
package radixsort

// RadixSort sorts integers digit by digit, starting with the ones digit.
// See RadixSortByKey for how it works; RadixSort is RadixSortByKey with the
// value itself as the key.
//
// Complexity: O(d * (n + 10)) time, where d is the number of decimal digits
// of max - min; O(n) extra space.
func RadixSort(xs []int) []int {
	return RadixSortByKey(xs, func(x int) int { return x })
}

// RadixSortByKey sorts elements by an integer key, one decimal digit per
// pass, least significant digit first. It never compares two keys.
//
// Each pass is a stable distribution into ten buckets (digit 0..9), read back
// in bucket order. Because every pass is stable, after the pass for digit d
// the elements are sorted by their last d+1 digits: ties on the current digit
// keep the order the previous passes established. That invariant is the whole
// correctness argument for LSD radix sort, and it also makes the sort stable
// (elements with equal keys keep their input order).
//
// Negative keys: every key is shifted by the minimum key, so the digits come
// from key - min >= 0. Whole elements move between buckets, so nothing needs
// to be "un-shifted" afterwards. (Taking digits of a negative number directly
// is a classic bug: in Go -45 % 10 is -5, an invalid bucket index.)
//
// Passes continue while place <= max - min, so there is always at least one
// pass and every digit of the largest shifted key is used. Shifted keys and
// place are uint64: the span of any two ints fits in it, while max - min in int
// overflows for keys of opposite sign that are more than 2^63 - 1 apart.
//
// Complexity: O(d * (n + 10)) time, d = number of digits of max - min;
// O(n) extra space for the buckets.
func RadixSortByKey[T any](xs []T, key func(T) int) []T {
	out := make([]T, len(xs)) // never nil, never aliases the input
	copy(out, xs)
	if len(out) == 0 {
		return out
	}
	low, high := key(out[0]), key(out[0])
	for _, x := range out {
		low, high = min(low, key(x)), max(high, key(x))
	}
	span := uint64(high) - uint64(low) // every shifted key lies in [0, span]

	buckets := make([][]T, 10)
	for place := uint64(1); ; place *= 10 {
		for d := range buckets {
			buckets[d] = buckets[d][:0] // reuse the backing arrays between passes
		}
		for _, x := range out { // input order in, so each bucket stays stable
			digit := (uint64(key(x)) - uint64(low)) / place % 10
			buckets[digit] = append(buckets[digit], x)
		}
		i := 0
		for _, bucket := range buckets {
			i += copy(out[i:], bucket)
		}
		if place > span/10 { // the next place would exceed span: all digits used
			break
		}
	}
	return out
}
