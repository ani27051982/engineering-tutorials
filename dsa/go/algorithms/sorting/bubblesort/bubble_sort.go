// Package bubblesort implements bubble sort.
//
// Like every sort in this repo it returns a NEW sorted slice and never
// modifies its input.
//
// Author: Animesh Kumar Dubey
package bubblesort

import "cmp"

// BubbleSort sorts by repeatedly walking the slice and swapping neighbours
// that are out of order. After pass p the p largest elements have "bubbled"
// to their final places at the end, so each pass stops one element earlier.
// A pass that makes no swap proves the slice is sorted and ends the sort
// early, which is what gives the O(n) best case.
//
// It is stable: neighbours are swapped only when the right one is STRICTLY
// smaller, so equal elements never pass each other.
//
// Complexity: O(n^2) time worst/average, O(n) best (already sorted);
// O(1) extra space besides the output copy.
func BubbleSort[T cmp.Ordered](xs []T) []T {
	return BubbleSortFunc(xs, cmp.Compare[T])
}

// BubbleSortFunc is BubbleSort ordered by compare, which returns a negative
// number when a < b, zero when they are equal and a positive number when
// a > b (the same convention as slices.SortFunc). Elements that compare
// equal keep their input order, so it can sort records by one field.
//
// Complexity: O(n^2) comparisons worst/average, O(n) best; O(1) extra space.
func BubbleSortFunc[T any](xs []T, compare func(a, b T) int) []T {
	out, _ := bubbleSortCountingPasses(xs, compare)
	return out
}

// bubbleSortCountingPasses does the work and also reports how many passes it
// made, so a unit test can check the early exit (a sorted input needs exactly
// one pass).
func bubbleSortCountingPasses[T any](xs []T, compare func(a, b T) int) ([]T, int) {
	out := make([]T, len(xs)) // never nil, never aliases the input
	copy(out, xs)
	passes := 0
	// Invariant: out[end+1:] holds the largest elements in their final order.
	for end := len(out) - 1; end > 0; end-- {
		passes++
		swapped := false
		for i := 0; i < end; i++ {
			// Strict "<": equal neighbours stay put, which keeps the sort stable.
			if compare(out[i+1], out[i]) < 0 {
				out[i], out[i+1] = out[i+1], out[i]
				swapped = true
			}
		}
		if !swapped {
			break // no swap in a whole pass: already sorted
		}
	}
	return out, passes
}
