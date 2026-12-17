//go:build regression

// Regression tests: algorithms sorting widerange fixture.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"slices"
	"testing"
)

// TestCoreFixtureSortingWideRange replays sorting.json "wide_range_cases"
// (values in [-10^9, 10^9]) against every sort in "wide_range_algorithms":
// all but counting sort, whose memory grows with max - min.
func TestCoreFixtureSortingWideRange(t *testing.T) {
	var f struct {
		WideRangeAlgorithms []string       `json:"wide_range_algorithms"`
		WideRangeCases      []coreSortCase `json:"wide_range_cases"`
	}
	loadFixture(t, "algorithms/sorting.json", &f)
	if len(f.WideRangeCases) == 0 {
		t.Fatal("no wide_range_cases")
	}
	sorts := coreAlgorithmsNamed(t, f.WideRangeAlgorithms, coreAllSorts)
	if _, ok := sorts["counting_sort"]; ok {
		t.Fatal("counting_sort is not expected among the wide-range sorts")
	}
	for _, c := range f.WideRangeCases {
		t.Run(c.Name, func(t *testing.T) {
			input := append([]int{}, c.Input...)
			original := slices.Clone(input)
			for name, sortFn := range sorts {
				assertJSONEqual(t, name, sortFn(input), c.Expected)
				if !slices.Equal(input, original) {
					t.Fatalf("%s mutated its input", name)
				}
			}
		})
	}
}
