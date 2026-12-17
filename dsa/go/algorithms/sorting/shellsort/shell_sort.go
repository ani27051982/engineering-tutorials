// Package shellsort implements Shell sort.
//
// Like every sort in this repo it returns a NEW sorted slice and never
// modifies its input.
//
// Author: Animesh Kumar Dubey
package shellsort

import "cmp"

// ShellSort is insertion sort on elements that are gap apart, run for a
// shrinking sequence of gaps. Large gaps move far-away elements a long way in
// one step; the final gap of 1 is a plain insertion sort on an almost sorted
// slice, which is cheap and is what guarantees the result is sorted.
//
// Gap sequence: Shell's original n/2, n/4, ..., 1 (integer division). Better
// sequences (Knuth's 1, 4, 13, 40, ..., Ciura's) improve the worst case but
// give the same output; this one keeps the lesson simple.
//
// It is NOT stable: a gapped move can jump an element over an equal one.
//
// Complexity: O(n^2) time worst case with these gaps, typically far better in
// practice (around O(n^1.5) on random data); O(1) extra space besides the
// output copy.
func ShellSort[T cmp.Ordered](xs []T) []T {
	out := make([]T, len(xs)) // never nil, never aliases the input
	copy(out, xs)
	for gap := len(out) / 2; gap > 0; gap /= 2 {
		// Invariant after this gap: every "gap-chain" out[k], out[k+gap],
		// out[k+2*gap], ... is sorted (the slice is gap-sorted).
		for i := gap; i < len(out); i++ {
			x := out[i]
			j := i
			for j >= gap && x < out[j-gap] {
				out[j] = out[j-gap] // shift the larger element one gap right
				j -= gap
			}
			out[j] = x
		}
	}
	return out
}
