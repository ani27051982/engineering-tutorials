//go:build regression

// Regression tests: algorithms twopointers threesum fixture.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"slices"
	"testing"

	"tutorials/dsa/algorithms/twopointers/threesum"
)

// TestMoreFixtureTwoPointersThreeSum runs the "three_sum" key of
// algorithms/twopointers.json.
func TestMoreFixtureTwoPointersThreeSum(t *testing.T) {
	var f struct {
		ThreeSum []struct {
			Name     string  `json:"name"`
			Array    []int   `json:"array"`
			Target   int     `json:"target"`
			Expected [][]int `json:"expected"`
		} `json:"three_sum"`
	}
	loadFixture(t, "algorithms/twopointers.json", &f)
	if len(f.ThreeSum) == 0 {
		t.Fatal("no three_sum cases")
	}
	for _, c := range f.ThreeSum {
		t.Run(c.Name, func(t *testing.T) {
			in := append([]int{}, c.Array...)
			assertJSONEqual(t, "ThreeSum", threesum.ThreeSum(in, c.Target), c.Expected)
			if !slices.Equal(in, c.Array) {
				t.Error("input was modified")
			}
		})
	}
}
