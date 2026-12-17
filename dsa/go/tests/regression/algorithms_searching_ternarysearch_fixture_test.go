//go:build regression

// Regression tests: algorithms searching ternarysearch fixture.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"encoding/json"
	"testing"

	"tutorials/dsa/algorithms/searching/ternarysearch"
)

// TestCoreFixtureSearchingTernarySearch replays searching.json
// "ternary_search": index of the peak of a strictly unimodal array, or
// "error" for an empty one.
func TestCoreFixtureSearchingTernarySearch(t *testing.T) {
	var f struct {
		Cases []struct {
			Name     string          `json:"name"`
			Array    []int           `json:"array"`
			Expected json.RawMessage `json:"expected"`
		} `json:"ternary_search"`
	}
	loadFixture(t, "algorithms/searching.json", &f)
	if len(f.Cases) == 0 {
		t.Fatal("no ternary_search cases")
	}
	for _, c := range f.Cases {
		t.Run(c.Name, func(t *testing.T) {
			got, err := ternarysearch.TernarySearch(c.Array)
			coreCheckOutcome(t, "TernarySearch", got, err, c.Expected)
		})
	}
}
