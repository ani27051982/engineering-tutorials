// Package mergesort shows merge sort as a divide-and-conquer algorithm that
// also COUNTS INVERSIONS: pairs that are out of order. The plain sorting
// lesson lives in algorithms/sorting/mergesort; this one is about using the
// merge step to answer a question the sort alone does not.
//
// Author: Animesh Kumar Dubey
package mergesort

// Result is what MergeSortCountInversions returns. The JSON tags match the
// shared fixtures.
type Result struct {
	// Sorted is a new ascending copy of the input.
	Sorted []int `json:"sorted"`
	// Inversions is the number of pairs i < j with items[i] > items[j].
	Inversions int `json:"inversions"`
}

// MergeSortCountInversions sorts a copy of items and counts its inversions,
// the pairs i < j with items[i] > items[j]. Equal values are NOT an
// inversion. The count measures how far the input is from sorted: 0 for
// sorted input, n(n-1)/2 for strictly decreasing input.
//
// Divide: split in half. Conquer: sort and count each half recursively.
// Combine: while merging, when right[j] is taken before the remaining
// left[i:], every one of those len(left)-i values is greater than right[j]
// and sits before it, so the count grows by len(left)-i at once. On a tie
// the merge takes from the LEFT half (<=), which keeps the sort stable and
// stops equal pairs from being counted.
//
// items is not modified. Complexity: O(n log n) time, O(n) extra space.
func MergeSortCountInversions(items []int) Result {
	a := append([]int{}, items...) // non-nil copy, even for nil input
	buf := make([]int, len(a))
	inv := sortCount(a, buf)
	return Result{Sorted: a, Inversions: inv}
}

// sortCount sorts a in place (using buf as merge scratch space of the same
// length) and returns the number of inversions in a.
func sortCount(a, buf []int) int {
	if len(a) <= 1 {
		return 0
	}
	mid := len(a) / 2
	inv := sortCount(a[:mid], buf[:mid]) + sortCount(a[mid:], buf[mid:])
	copy(buf, a)
	left, right := buf[:mid], buf[mid:]
	i, j, k := 0, 0, 0
	for i < len(left) && j < len(right) {
		if left[i] <= right[j] { // <=: ties come from the left, not an inversion
			a[k] = left[i]
			i++
		} else {
			a[k] = right[j]
			inv += len(left) - i // right[j] jumps over every remaining left value
			j++
		}
		k++
	}
	k += copy(a[k:], left[i:])
	copy(a[k:], right[j:])
	return inv
}
