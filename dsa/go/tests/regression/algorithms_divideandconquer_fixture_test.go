//go:build regression

// Regression tests: algorithms divideandconquer fixture.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"encoding/json"
	"slices"
	"testing"

	"tutorials/dsa/algorithms/divideandconquer/closestpair"
	"tutorials/dsa/algorithms/divideandconquer/mergesort"
	"tutorials/dsa/algorithms/divideandconquer/quickselect"
	"tutorials/dsa/algorithms/divideandconquer/strassen"
)

// TestMoreFixtureDivideAndConquer runs algorithms/divideandconquer.json, one
// section per algorithm folder.
func TestMoreFixtureDivideAndConquer(t *testing.T) {
	var f struct {
		Inversions []struct {
			Name       string `json:"name"`
			Array      []int  `json:"array"`
			Sorted     []int  `json:"sorted"`
			Inversions int    `json:"inversions"`
		} `json:"inversions"`
		Quickselect []struct {
			Name     string          `json:"name"`
			Array    []int           `json:"array"`
			K        int             `json:"k"`
			Expected json.RawMessage `json:"expected"`
		} `json:"quickselect"`
		ClosestPair []struct {
			Name     string          `json:"name"`
			Points   [][2]int        `json:"points"`
			Expected json.RawMessage `json:"expected"`
		} `json:"closest_pair"`
		Strassen []struct {
			Name     string          `json:"name"`
			A        [][]int         `json:"a"`
			B        [][]int         `json:"b"`
			Expected json.RawMessage `json:"expected"`
		} `json:"strassen"`
	}
	loadFixture(t, "algorithms/divideandconquer.json", &f)
	if len(f.Inversions) == 0 || len(f.Quickselect) == 0 || len(f.ClosestPair) == 0 || len(f.Strassen) == 0 {
		t.Fatal("algorithms/divideandconquer.json is missing a key")
	}

	for _, c := range f.Inversions {
		t.Run("inversions/"+c.Name, func(t *testing.T) {
			in := append([]int{}, c.Array...)
			got := mergesort.MergeSortCountInversions(in)
			assertJSONEqual(t, "sorted", got.Sorted, c.Sorted)
			if got.Inversions != c.Inversions {
				t.Errorf("inversions = %d, want %d", got.Inversions, c.Inversions)
			}
			if !slices.Equal(in, c.Array) {
				t.Error("input was modified")
			}
		})
	}
	for _, c := range f.Quickselect {
		t.Run("quickselect/"+c.Name, func(t *testing.T) {
			in := append([]int{}, c.Array...)
			got, err := quickselect.Quickselect(in, c.K)
			moreCheck(t, "Quickselect", got, err, c.Expected)
			if !slices.Equal(in, c.Array) {
				t.Error("input was modified")
			}
		})
	}
	for _, c := range f.ClosestPair {
		t.Run("closest_pair/"+c.Name, func(t *testing.T) {
			pts := make([]closestpair.Point, len(c.Points))
			copy(pts, c.Points)
			got, err := closestpair.ClosestPair(pts)
			moreCheck(t, "ClosestPair", got, err, c.Expected)
		})
	}
	for _, c := range f.Strassen {
		t.Run("strassen/"+c.Name, func(t *testing.T) {
			got, err := strassen.Strassen(c.A, c.B)
			moreCheck(t, "Strassen", got, err, c.Expected)
		})
	}
}
