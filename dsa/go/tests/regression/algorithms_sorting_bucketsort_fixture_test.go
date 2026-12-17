//go:build regression

// Regression tests: algorithms sorting bucketsort fixture.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"testing"

	"tutorials/dsa/algorithms/sorting/bucketsort"
)

// TestCoreFixtureSortingBucketSort runs the original cases of
// algorithms/sorting.json against BucketSort. The newer keys (extra_cases,
// wide_range_cases, stability_cases) are replayed for every sort in
// algorithms_sorting_{extracases,widerange,stability}_fixture_test.go.
func TestCoreFixtureSortingBucketSort(t *testing.T) {
	runSortingFixture(t, map[string]func([]int) []int{"BucketSort": bucketsort.BucketSort})
}
