//go:build regression

// Regression tests: algorithms sorting bubblesort fixture.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"testing"

	"tutorials/dsa/algorithms/sorting/bubblesort"
)

// TestCoreFixtureSortingBubbleSort runs the original cases of
// algorithms/sorting.json against BubbleSort. The newer keys (extra_cases,
// wide_range_cases, stability_cases) are replayed for every sort in
// algorithms_sorting_{extracases,widerange,stability}_fixture_test.go.
func TestCoreFixtureSortingBubbleSort(t *testing.T) {
	runSortingFixture(t, map[string]func([]int) []int{"BubbleSort": bubblesort.BubbleSort[int]})
}
