//go:build regression

// Regression tests: algorithms sorting shellsort fixture.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"testing"

	"tutorials/dsa/algorithms/sorting/shellsort"
)

// TestCoreFixtureSortingShellSort runs the original cases of
// algorithms/sorting.json against ShellSort. The newer keys (extra_cases,
// wide_range_cases, stability_cases) are replayed for every sort in
// algorithms_sorting_{extracases,widerange,stability}_fixture_test.go.
func TestCoreFixtureSortingShellSort(t *testing.T) {
	runSortingFixture(t, map[string]func([]int) []int{"ShellSort": shellsort.ShellSort[int]})
}
