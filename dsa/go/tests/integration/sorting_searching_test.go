//go:build integration

package integration

import (
	"math/rand"
	"testing"

	"tutorials/dsa/algorithms/searching"
	"tutorials/dsa/algorithms/sorting"
)

// sorters lists every sorting algorithm under test.
var sorters = map[string]func([]int) []int{
	"InsertionSort": sorting.InsertionSort[int],
	"MergeSort":     sorting.MergeSort[int],
	"QuickSort":     sorting.QuickSort[int],
	"HeapSort":      sorting.HeapSort[int],
	"CountingSort":  sorting.CountingSort,
}

// TestEverySortFeedsBinarySearch checks that the output of each sort is a
// valid input for BinarySearch and LowerBound: every element is found at its
// leftmost position, and LowerBound agrees with it.
func TestEverySortFeedsBinarySearch(t *testing.T) {
	rng := rand.New(rand.NewSource(7))
	input := make([]int, 300)
	for i := range input {
		input[i] = rng.Intn(100) - 50 // duplicates are guaranteed
	}
	for name, sortFn := range sorters {
		sorted := sortFn(input)
		for _, x := range input {
			idx := searching.BinarySearch(sorted, x)
			if idx < 0 || sorted[idx] != x {
				t.Fatalf("%s: BinarySearch(%d) = %d", name, x, idx)
			}
			if idx > 0 && sorted[idx-1] == x {
				t.Fatalf("%s: BinarySearch(%d) = %d is not the leftmost index", name, x, idx)
			}
			if lb := searching.LowerBound(sorted, x); lb != idx {
				t.Fatalf("%s: LowerBound(%d) = %d, BinarySearch = %d", name, x, lb, idx)
			}
		}
		// A value that is not present gets -1 and a valid insertion point.
		if searching.BinarySearch(sorted, 1000) != -1 || searching.LowerBound(sorted, 1000) != len(sorted) {
			t.Fatalf("%s: absent value handled incorrectly", name)
		}
	}
}
