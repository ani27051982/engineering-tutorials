//go:build regression

// Regression tests: algorithms dynamicprogramming editdistance fixture.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"fmt"
	"testing"

	"tutorials/dsa/algorithms/dynamicprogramming/editdistance"
)

// TestMoreFixtureDynamicProgrammingEditDistance runs the "edit_distance" key
// of algorithms/dynamicprogramming.json.
func TestMoreFixtureDynamicProgrammingEditDistance(t *testing.T) {
	var f struct {
		EditDistance []struct {
			A        string `json:"a"`
			B        string `json:"b"`
			Expected int    `json:"expected"`
		} `json:"edit_distance"`
	}
	loadFixture(t, "algorithms/dynamicprogramming.json", &f)
	if len(f.EditDistance) == 0 {
		t.Fatal("no edit_distance cases")
	}
	for _, c := range f.EditDistance {
		t.Run(fmt.Sprintf("%q/%q", c.A, c.B), func(t *testing.T) {
			if got := editdistance.EditDistance(c.A, c.B); got != c.Expected {
				t.Errorf("EditDistance = %d, want %d", got, c.Expected)
			}
		})
	}
}
