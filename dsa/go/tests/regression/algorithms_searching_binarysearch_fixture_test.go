//go:build regression

// Regression tests: algorithms searching binarysearch fixture.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"testing"

	"tutorials/dsa/algorithms/searching/binarysearch"
)

// TestCoreFixtureSearchingSearchRotated replays searching.json
// "search_rotated": sorted distinct values rotated by any amount.
func TestCoreFixtureSearchingSearchRotated(t *testing.T) {
	var f struct {
		Cases []struct {
			Name     string `json:"name"`
			Array    []int  `json:"array"`
			Target   int    `json:"target"`
			Expected int    `json:"expected"`
		} `json:"search_rotated"`
	}
	loadFixture(t, "algorithms/searching.json", &f)
	if len(f.Cases) == 0 {
		t.Fatal("no search_rotated cases")
	}
	for _, c := range f.Cases {
		t.Run(c.Name, func(t *testing.T) {
			if got := binarysearch.SearchRotated(c.Array, c.Target); got != c.Expected {
				t.Errorf("SearchRotated = %d, want %d", got, c.Expected)
			}
		})
	}
}
