// Package insertionsort implements insertion sort.
//
// Like every sort in this repo it returns a NEW sorted slice and never
// modifies its input. That costs O(n) extra memory but means callers can pass
// a slice they still need.
//
// Author: Animesh Kumar Dubey
package insertionsort

import "cmp"

// InsertionSort sorts by growing a sorted prefix one element at a time,
// sliding each new element left past every larger one.
//
// It is the fastest choice for tiny or nearly sorted inputs: on sorted input
// the inner loop never runs, giving O(n). It is stable.
//
// Complexity: O(n^2) time worst/average, O(n) best; O(1) extra space besides
// the output copy.
func InsertionSort[T cmp.Ordered](xs []T) []T {
	// make + copy (not slices.Clone) so the result is non-nil even for nil xs.
	out := make([]T, len(xs))
	copy(out, xs)
	// Invariant: out[:i] is sorted.
	for i := 1; i < len(out); i++ {
		x := out[i]
		j := i - 1
		// Strict ">" keeps equal elements in their original order (stable).
		for j >= 0 && out[j] > x {
			out[j+1] = out[j]
			j--
		}
		out[j+1] = x
	}
	return out
}
