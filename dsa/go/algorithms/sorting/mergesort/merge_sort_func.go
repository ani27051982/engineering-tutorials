// Generic stable merge sort ordered by a comparison function, with a merge
// helper that takes from the left half on ties.
//
// Author: Animesh Kumar Dubey

package mergesort

// MergeSortFunc is MergeSort ordered by compare, which returns a negative
// number when a < b, zero when they are equal and a positive number when
// a > b (the slices.SortFunc convention; cmp.Compare is one).
//
// It is stable: the left half is the first n/2 elements and the merge takes
// from the LEFT half on ties, so records with equal keys keep their input
// order.
//
// Complexity: O(n log n) time in every case; O(n) extra space.
func MergeSortFunc[T any](xs []T, compare func(a, b T) int) []T {
	if len(xs) <= 1 {
		out := make([]T, len(xs)) // never nil, and never aliases the input
		copy(out, xs)
		return out
	}
	mid := len(xs) / 2
	return mergeFunc(MergeSortFunc(xs[:mid], compare), MergeSortFunc(xs[mid:], compare), compare)
}

// mergeFunc combines two sorted slices into one new sorted slice, taking from
// left when the heads compare equal.
func mergeFunc[T any](left, right []T, compare func(a, b T) int) []T {
	out := make([]T, 0, len(left)+len(right))
	i, j := 0, 0
	for i < len(left) && j < len(right) {
		if compare(left[i], right[j]) <= 0 { // "<=": left wins ties (stability)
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
