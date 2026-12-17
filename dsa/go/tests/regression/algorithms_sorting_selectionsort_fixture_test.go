//go:build regression

// Regression tests: algorithms sorting selectionsort fixture.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"testing"

	"tutorials/dsa/algorithms/sorting/selectionsort"
)

// TestCoreFixtureSortingSelectionSort runs the original cases of
// algorithms/sorting.json against SelectionSort. The newer keys (extra_cases,
// wide_range_cases, stability_cases) are replayed for every sort in
// algorithms_sorting_{extracases,widerange,stability}_fixture_test.go.
func TestCoreFixtureSortingSelectionSort(t *testing.T) {
	runSortingFixture(t, map[string]func([]int) []int{"SelectionSort": selectionsort.SelectionSort[int]})
}
