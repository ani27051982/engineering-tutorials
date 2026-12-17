// Package selectionsort implements selection sort.
//
// Like every sort in this repo it returns a NEW sorted slice and never
// modifies its input.
//
// Author: Animesh Kumar Dubey
package selectionsort

import "cmp"

// SelectionSort repeatedly selects the minimum of the unsorted suffix and
// swaps it to the front of that suffix. On ties the FIRST minimum is chosen
// (strict "<"), which makes the output deterministic.
//
// It is NOT stable: the long-distance swap can jump an element over an equal
// one (sorting [2a, 2b, 1] swaps 2a to the end: [1, 2b, 2a]). Its one real
// strength is that it makes at most n-1 swaps, so it suits data where writes
// are much more expensive than reads.
//
// Complexity: O(n^2) comparisons in every case (it cannot detect sorted
// input), at most n-1 swaps; O(1) extra space besides the output copy.
func SelectionSort[T cmp.Ordered](xs []T) []T {
	out := make([]T, len(xs)) // never nil, never aliases the input
	copy(out, xs)
	// Invariant: out[:i] holds the i smallest elements, in sorted order.
	for i := range out {
		smallest := i
		for j := i + 1; j < len(out); j++ {
			if out[j] < out[smallest] { // strict: keep the first minimum
				smallest = j
			}
		}
		out[i], out[smallest] = out[smallest], out[i]
	}
	return out
}
