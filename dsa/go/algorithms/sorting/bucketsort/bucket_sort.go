// Package bucketsort implements bucket sort for integers.
//
// Like every sort in this repo it returns a NEW sorted slice and never
// modifies its input.
//
// Author: Animesh Kumar Dubey
package bucketsort

import "math/bits"

// BucketSort spreads the n values over n buckets that split [min, max] into
// equal-width ranges, insertion-sorts each bucket and concatenates them.
// See BucketSortByKey for the details; BucketSort uses the value as its key.
//
// Complexity: O(n) expected time for uniformly spread values, O(n^2) worst
// (everything in one bucket); O(n) extra space.
func BucketSort(xs []int) []int {
	return BucketSortByKey(xs, func(x int) int { return x })
}

// BucketSortByKey sorts elements by an integer key with n = len(xs) buckets.
//
// The bucket of an element with key k is
//
//	(k - min) * n / (max - min + 1)
//
// (integer division). Because k - min <= max - min < max - min + 1, the
// index is always in [0, n-1], and the maximum lands in the LAST bucket.
// Dividing by max - min instead (a common slip) puts the maximum in bucket n,
// one past the end. The product (k - min) * n does not always fit in 64 bits (a
// million nanosecond timestamps spread over a day already reach 8.6*10^19), so
// bucketIndex computes it in 128 bits.
//
// Bucket order follows key order (a larger key never lands in an earlier
// bucket), so sorting each bucket and concatenating sorts everything.
// Elements are dropped into buckets in input order and each bucket is
// insertion-sorted (stable), so the whole sort is stable.
//
// Complexity: O(n) expected for keys spread evenly over their range (about one
// element per bucket); O(n^2) worst case when most keys share a bucket;
// O(n) extra space.
func BucketSortByKey[T any](xs []T, key func(T) int) []T {
	n := len(xs)
	out := make([]T, 0, n) // never nil
	if n == 0 {
		return out
	}
	low, high := key(xs[0]), key(xs[0])
	for _, x := range xs {
		low, high = min(low, key(x)), max(high, key(x))
	}
	buckets := make([][]T, n)
	for _, x := range xs {
		b := bucketIndex(key(x), low, high, n)
		buckets[b] = append(buckets[b], x)
	}
	for _, bucket := range buckets {
		insertionSortByKey(bucket, key)
		out = append(out, bucket...)
	}
	return out
}

// bucketIndex returns (k - low) * n / (high - low + 1) for low <= k <= high,
// exactly for every int. Differences are taken in uint64, where the span of any
// two ints fits; bits.Mul64 gives the 128-bit product and bits.Div64 divides it.
func bucketIndex(k, low, high, n int) int {
	hi, lo := bits.Mul64(uint64(k)-uint64(low), uint64(n))
	width := uint64(high) - uint64(low) + 1 // "+1" keeps the maximum inside bucket n-1
	if width == 0 {                         // the span is 2^64 - 1, so width is 2^64: keep the high half
		return int(hi)
	}
	b, _ := bits.Div64(hi, lo, width)
	return int(b)
}

// insertionSortByKey sorts a bucket in place, stably. Buckets are expected to
// be tiny, which is exactly where insertion sort shines.
func insertionSortByKey[T any](a []T, key func(T) int) {
	for i := 1; i < len(a); i++ {
		x := a[i]
		j := i - 1
		for j >= 0 && key(a[j]) > key(x) { // strict: equal keys keep their order
			a[j+1] = a[j]
			j--
		}
		a[j+1] = x
	}
}
