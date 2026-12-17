//go:build integration

// Integration tests: algorithms sorting search.
//
// Author: Animesh Kumar Dubey

package integration

import (
	"testing"

	"tutorials/dsa/algorithms/searching/binarysearch"
	"tutorials/dsa/algorithms/sorting/countingsort"
	"tutorials/dsa/algorithms/sorting/heapsort"
	"tutorials/dsa/algorithms/sorting/insertionsort"
	"tutorials/dsa/algorithms/sorting/mergesort"
	"tutorials/dsa/algorithms/sorting/quicksort"
)

// sortsFeedingBinarySearch lists the sorts checked by this scenario. A new
// sort gets its own scenario file that calls checkSortFeedsBinarySearch.
var sortsFeedingBinarySearch = map[string]func([]int) []int{
	"InsertionSort": insertionsort.InsertionSort[int],
	"MergeSort":     mergesort.MergeSort[int],
	"QuickSort":     quicksort.QuickSort[int],
	"HeapSort":      heapsort.HeapSort[int],
	"CountingSort":  countingsort.CountingSort,
}

// TestEverySortFeedsBinarySearch checks that the output of each sort is a
// valid input for BinarySearch and LowerBound.
func TestEverySortFeedsBinarySearch(t *testing.T) {
	for name, sortFn := range sortsFeedingBinarySearch {
		checkSortFeedsBinarySearch(t, name, sortFn)
	}
}

// checkSortFeedsBinarySearch sorts a seeded random input with duplicates and
// checks that every element is found at its leftmost position, that
// LowerBound agrees, and that an absent value gets -1 and a valid insertion
// point.
func checkSortFeedsBinarySearch(t *testing.T, name string, sortFn func([]int) []int) {
	t.Helper()
	input := randomInts(7, 300, 100)
	for i := range input {
		input[i] -= 50 // include negatives
	}
	sorted := sortFn(input)
	for _, x := range input {
		idx := binarysearch.BinarySearch(sorted, x)
		if idx < 0 || sorted[idx] != x {
			t.Fatalf("%s: BinarySearch(%d) = %d", name, x, idx)
		}
		if idx > 0 && sorted[idx-1] == x {
			t.Fatalf("%s: BinarySearch(%d) = %d is not the leftmost index", name, x, idx)
		}
		if lb := binarysearch.LowerBound(sorted, x); lb != idx {
			t.Fatalf("%s: LowerBound(%d) = %d, BinarySearch = %d", name, x, lb, idx)
		}
	}
	if binarysearch.BinarySearch(sorted, 1000) != -1 || binarysearch.LowerBound(sorted, 1000) != len(sorted) {
		t.Fatalf("%s: absent value handled incorrectly", name)
	}
}
