// Package removeduplicates removes duplicates from a sorted slice with a
// slow and a fast pointer.
//
// Author: Animesh Kumar Dubey
package removeduplicates

// RemoveDuplicates returns a NEW slice with consecutive duplicates of an
// ascending slice removed, so each value appears once. The input is not
// modified, and the result is never nil.
//
// A "slow" pointer (the end of out) marks the last kept value and a "fast"
// pointer (the loop index) scans ahead for the next different value.
//
// Complexity: O(n) time, O(n) space for the result.
func RemoveDuplicates[T comparable](sorted []T) []T {
	out := make([]T, 0, len(sorted))
	for i, x := range sorted {
		if i == 0 || x != out[len(out)-1] {
			out = append(out, x)
		}
	}
	return out
}
