//go:build regression

// Regression tests: algorithms searching sortedsearch fixture.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"testing"

	"tutorials/dsa/algorithms/searching/binarysearch"
	"tutorials/dsa/algorithms/searching/exponentialsearch"
	"tutorials/dsa/algorithms/searching/interpolationsearch"
	"tutorials/dsa/algorithms/searching/jumpsearch"
)

// coreSortedSearches maps searching.json "sorted_search_algorithms" names to
// the Go functions. All of them return the leftmost index or -1.
var coreSortedSearches = map[string]func([]int, int) int{
	"binary_search":        binarysearch.BinarySearch[int],
	"jump_search":          jumpsearch.JumpSearch[int],
	"interpolation_search": interpolationsearch.InterpolationSearch,
	"exponential_search":   exponentialsearch.ExponentialSearch[int],
}

// TestCoreFixtureSearchingSortedSearch replays searching.json
// "sorted_search" against every algorithm in "sorted_search_algorithms",
// plus LowerBound against the "lower_bound" field.
func TestCoreFixtureSearchingSortedSearch(t *testing.T) {
	var f struct {
		Algorithms []string `json:"sorted_search_algorithms"`
		Cases      []struct {
			Name       string `json:"name"`
			Array      []int  `json:"array"`
			Target     int    `json:"target"`
			Expected   int    `json:"expected"`
			LowerBound int    `json:"lower_bound"`
		} `json:"sorted_search"`
	}
	loadFixture(t, "algorithms/searching.json", &f)
	if len(f.Cases) == 0 {
		t.Fatal("no sorted_search cases")
	}
	searches := coreAlgorithmsNamed(t, f.Algorithms, coreSortedSearches)
	for _, c := range f.Cases {
		t.Run(c.Name, func(t *testing.T) {
			for name, search := range searches {
				if got := search(c.Array, c.Target); got != c.Expected {
					t.Errorf("%s = %d, want %d", name, got, c.Expected)
				}
			}
			if got := binarysearch.LowerBound(c.Array, c.Target); got != c.LowerBound {
				t.Errorf("LowerBound = %d, want %d", got, c.LowerBound)
			}
		})
	}
}

// TestCoreFixtureSearchingOriginalCasesAllSortedSearches replays the
// original searching.json "cases" (already run against BinarySearch and
// LowerBound by TestFixtureSearching) against the three newer sorted
// searches, whose answer must equal the "binary_search" field.
func TestCoreFixtureSearchingOriginalCasesAllSortedSearches(t *testing.T) {
	var f struct {
		Cases []struct {
			Name         string `json:"name"`
			Array        []int  `json:"array"`
			Target       int    `json:"target"`
			BinarySearch int    `json:"binary_search"`
		} `json:"cases"`
	}
	loadFixture(t, "algorithms/searching.json", &f)
	if len(f.Cases) == 0 {
		t.Fatal("no cases")
	}
	for _, c := range f.Cases {
		t.Run(c.Name, func(t *testing.T) {
			for name, search := range coreSortedSearches {
				if got := search(c.Array, c.Target); got != c.BinarySearch {
					t.Errorf("%s = %d, want %d", name, got, c.BinarySearch)
				}
			}
		})
	}
}
