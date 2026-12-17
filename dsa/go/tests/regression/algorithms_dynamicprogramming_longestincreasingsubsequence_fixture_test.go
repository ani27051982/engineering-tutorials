//go:build regression

// Regression tests: algorithms dynamicprogramming longestincreasingsubsequence
// fixture.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"slices"
	"testing"

	"tutorials/dsa/algorithms/dynamicprogramming/longestincreasingsubsequence"
)

// TestMoreFixtureDynamicProgrammingLIS runs the "lis" key of
// algorithms/dynamicprogramming.json: both the length and the canonical
// sequence, and checks the input is not modified.
func TestMoreFixtureDynamicProgrammingLIS(t *testing.T) {
	var f struct {
		LIS []struct {
			Name     string `json:"name"`
			Array    []int  `json:"array"`
			Length   int    `json:"length"`
			Sequence []int  `json:"sequence"`
		} `json:"lis"`
	}
	loadFixture(t, "algorithms/dynamicprogramming.json", &f)
	if len(f.LIS) == 0 {
		t.Fatal("no lis cases")
	}
	for _, c := range f.LIS {
		t.Run(c.Name, func(t *testing.T) {
			in := append([]int{}, c.Array...)
			if got := longestincreasingsubsequence.LISLength(in); got != c.Length {
				t.Errorf("LISLength = %d, want %d", got, c.Length)
			}
			assertJSONEqual(t, "LISSequence", longestincreasingsubsequence.LISSequence(in), c.Sequence)
			if !slices.Equal(in, c.Array) {
				t.Error("input was modified")
			}
		})
	}
}
