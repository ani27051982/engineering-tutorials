//go:build regression

// Regression tests: algorithms sorting extracases fixture.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"slices"
	"testing"
)

// TestCoreFixtureSortingExtraCases replays sorting.json "extra_cases"
// (timsort runs of 64+ elements, multi-digit radix keys, negatives, bucket
// edge cases) against every sort named in "algorithms": all eleven.
func TestCoreFixtureSortingExtraCases(t *testing.T) {
	var f struct {
		Algorithms []string       `json:"algorithms"`
		ExtraCases []coreSortCase `json:"extra_cases"`
	}
	loadFixture(t, "algorithms/sorting.json", &f)
	if len(f.ExtraCases) == 0 {
		t.Fatal("no extra_cases")
	}
	sorts := coreAlgorithmsNamed(t, f.Algorithms, coreAllSorts)
	if len(sorts) != len(coreAllSorts) {
		t.Fatalf("fixture lists %d sorts, Go has %d", len(sorts), len(coreAllSorts))
	}
	for _, c := range f.ExtraCases {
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
