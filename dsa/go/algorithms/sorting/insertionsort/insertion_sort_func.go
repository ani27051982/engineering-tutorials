// Generic stable insertion sort ordered by a comparison function, returning a
// sorted copy without modifying the input slice.
//
// Author: Animesh Kumar Dubey

package insertionsort

// InsertionSortFunc is InsertionSort ordered by compare, which returns a
// negative number when a < b, zero when they are equal and a positive number
// when a > b (the slices.SortFunc convention; cmp.Compare is one).
//
// It is stable: an element only moves left past elements that compare
// STRICTLY greater, so records with equal keys keep their input order. That
// makes it usable for sorting records by one field.
//
// Complexity: O(n^2) comparisons worst/average, O(n) best; O(1) extra space
// besides the output copy.
func InsertionSortFunc[T any](xs []T, compare func(a, b T) int) []T {
	out := make([]T, len(xs)) // never nil, never aliases the input
	copy(out, xs)
	// Invariant: out[:i] is sorted (and stable among equal keys).
	for i := 1; i < len(out); i++ {
		x := out[i]
		j := i - 1
		for j >= 0 && compare(out[j], x) > 0 {
			out[j+1] = out[j]
			j--
		}
		out[j+1] = x
	}
	return out
}
