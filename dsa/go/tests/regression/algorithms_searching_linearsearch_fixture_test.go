//go:build regression

// Regression tests: algorithms searching linearsearch fixture.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"testing"

	"tutorials/dsa/algorithms/searching/linearsearch"
)

// TestCoreFixtureSearchingLinearSearch replays searching.json
// "linear_search": unsorted arrays, first index or -1.
func TestCoreFixtureSearchingLinearSearch(t *testing.T) {
	var f struct {
		Cases []struct {
			Name     string `json:"name"`
			Array    []int  `json:"array"`
			Target   int    `json:"target"`
			Expected int    `json:"expected"`
		} `json:"linear_search"`
	}
	loadFixture(t, "algorithms/searching.json", &f)
	if len(f.Cases) == 0 {
		t.Fatal("no linear_search cases")
	}
	for _, c := range f.Cases {
		t.Run(c.Name, func(t *testing.T) {
			if got := linearsearch.LinearSearch(c.Array, c.Target); got != c.Expected {
				t.Errorf("LinearSearch = %d, want %d", got, c.Expected)
			}
		})
	}
}
