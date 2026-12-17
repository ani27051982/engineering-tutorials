//go:build regression

// Regression tests: algorithms sorting radixsort fixture.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"testing"

	"tutorials/dsa/algorithms/sorting/radixsort"
)

// TestCoreFixtureSortingRadixSort runs the original cases of
// algorithms/sorting.json against RadixSort. The newer keys (extra_cases,
// wide_range_cases, stability_cases) are replayed for every sort in
// algorithms_sorting_{extracases,widerange,stability}_fixture_test.go.
func TestCoreFixtureSortingRadixSort(t *testing.T) {
	runSortingFixture(t, map[string]func([]int) []int{"RadixSort": radixsort.RadixSort})
}
