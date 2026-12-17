//go:build regression

// Regression tests: algorithms sorting stability fixture.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"slices"
	"testing"
)

// TestCoreFixtureSortingStability replays sorting.json "stability_cases"
// against the record API of every sort in "stable_algorithms". Records are
// [key, tag]; only the key is compared, and tags inside each equal-key group
// are in descending order, so comparing whole records would fail.
func TestCoreFixtureSortingStability(t *testing.T) {
	var f struct {
		StableAlgorithms []string `json:"stable_algorithms"`
		StabilityCases   []struct {
			Name     string           `json:"name"`
			Records  []coreSortRecord `json:"records"`
			Expected []coreSortRecord `json:"expected"`
		} `json:"stability_cases"`
	}
	loadFixture(t, "algorithms/sorting.json", &f)
	if len(f.StabilityCases) == 0 {
		t.Fatal("no stability_cases")
	}
	sorts := coreAlgorithmsNamed(t, f.StableAlgorithms, coreStableSorts)
	for _, c := range f.StabilityCases {
		t.Run(c.Name, func(t *testing.T) {
			records := append([]coreSortRecord{}, c.Records...)
			original := slices.Clone(records)
			for name, sortFn := range sorts {
				got := sortFn(records)
				if !slices.Equal(got, c.Expected) || len(got) != len(c.Expected) {
					t.Errorf("%s: got %v, want %v", name, got, c.Expected)
				}
				if !slices.Equal(records, original) {
					t.Fatalf("%s mutated its input", name)
				}
			}
		})
	}
}
