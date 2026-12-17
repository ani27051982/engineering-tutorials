//go:build regression

// Regression tests: algorithms searching fixture.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"testing"

	"tutorials/dsa/algorithms/searching/binarysearch"
)

// TestFixtureSearching runs algorithms/searching.json: each case gives the
// expected leftmost BinarySearch index and the LowerBound insertion point.
func TestFixtureSearching(t *testing.T) {
	var f struct {
		Cases []struct {
			Name         string `json:"name"`
			Array        []int  `json:"array"`
			Target       int    `json:"target"`
			BinarySearch int    `json:"binary_search"`
			LowerBound   int    `json:"lower_bound"`
		} `json:"cases"`
	}
	loadFixture(t, "algorithms/searching.json", &f)
	for _, c := range f.Cases {
		t.Run(c.Name, func(t *testing.T) {
			if got := binarysearch.BinarySearch(c.Array, c.Target); got != c.BinarySearch {
				t.Errorf("BinarySearch = %d, want %d", got, c.BinarySearch)
			}
			if got := binarysearch.LowerBound(c.Array, c.Target); got != c.LowerBound {
				t.Errorf("LowerBound = %d, want %d", got, c.LowerBound)
			}
		})
	}
}
