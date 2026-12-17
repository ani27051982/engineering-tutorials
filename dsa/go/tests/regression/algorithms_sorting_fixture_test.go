//go:build regression

// Regression tests: algorithms sorting fixture.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"testing"

	"tutorials/dsa/algorithms/sorting/countingsort"
	"tutorials/dsa/algorithms/sorting/heapsort"
	"tutorials/dsa/algorithms/sorting/insertionsort"
	"tutorials/dsa/algorithms/sorting/mergesort"
	"tutorials/dsa/algorithms/sorting/quicksort"
)

// TestFixtureSorting runs every case of algorithms/sorting.json against the
// five original sorts. A new sort adds its own file with its own
// TestFixtureSorting<Name> that calls runSortingFixture; this table stays as
// it is.
func TestFixtureSorting(t *testing.T) {
	runSortingFixture(t, map[string]func([]int) []int{
		"InsertionSort": insertionsort.InsertionSort[int],
		"MergeSort":     mergesort.MergeSort[int],
		"QuickSort":     quicksort.QuickSort[int],
		"HeapSort":      heapsort.HeapSort[int],
		"CountingSort":  countingsort.CountingSort,
	})
}
