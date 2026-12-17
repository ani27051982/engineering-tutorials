// Package mergesort implements top-down merge sort.
//
// Like every sort in this repo it returns a NEW sorted slice and never
// modifies its input.
//
// Author: Animesh Kumar Dubey
package mergesort

import "cmp"

// MergeSort splits the input in half, sorts each half recursively and merges
// the two sorted halves. It is stable.
//
// Complexity: O(n log n) time in every case; O(n) extra space for merging;
// O(log n) recursion depth.
func MergeSort[T cmp.Ordered](xs []T) []T {
	if len(xs) <= 1 {
		out := make([]T, len(xs)) // never nil, and never aliases the input
		copy(out, xs)
		return out
	}
	mid := len(xs) / 2
	return merge(MergeSort(xs[:mid]), MergeSort(xs[mid:]))
}

// merge combines two sorted slices into one new sorted slice.
func merge[T cmp.Ordered](left, right []T) []T {
	out := make([]T, 0, len(left)+len(right))
	i, j := 0, 0
	for i < len(left) && j < len(right) {
		// "<=" takes from the left on ties, which is what makes MergeSort stable.
		if left[i] <= right[j] {
			out = append(out, left[i])
			i++
		} else {
			out = append(out, right[j])
			j++
		}
	}
	out = append(out, left[i:]...)
	return append(out, right[j:]...)
}
