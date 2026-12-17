//go:build regression

// Regression tests: algorithms bitmanipulation fixture.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"encoding/json"
	"fmt"
	"testing"

	"tutorials/dsa/algorithms/bitmanipulation/bitmasksubsets"
	"tutorials/dsa/algorithms/bitmanipulation/countsetbits"
	"tutorials/dsa/algorithms/bitmanipulation/poweroftwo"
	"tutorials/dsa/algorithms/bitmanipulation/singlenumber"
)

// TestMoreFixtureBitManipulation runs algorithms/bitmanipulation.json, one
// section per algorithm folder.
func TestMoreFixtureBitManipulation(t *testing.T) {
	var f struct {
		CountSetBits []struct {
			N        int64           `json:"n"`
			Expected json.RawMessage `json:"expected"`
		} `json:"count_set_bits"`
		IsPowerOfTwo []struct {
			N        int64 `json:"n"`
			Expected bool  `json:"expected"`
		} `json:"is_power_of_two"`
		SingleNumber []struct {
			Array    []int           `json:"array"`
			Expected json.RawMessage `json:"expected"`
		} `json:"single_number"`
		BitmaskSubsets []struct {
			Items    []int           `json:"items"`
			Expected json.RawMessage `json:"expected"`
		} `json:"bitmask_subsets"`
	}
	loadFixture(t, "algorithms/bitmanipulation.json", &f)
	if len(f.CountSetBits) == 0 || len(f.IsPowerOfTwo) == 0 || len(f.SingleNumber) == 0 || len(f.BitmaskSubsets) == 0 {
		t.Fatal("algorithms/bitmanipulation.json is missing a key")
	}

	for _, c := range f.CountSetBits {
		t.Run(fmt.Sprintf("count_set_bits/%d", c.N), func(t *testing.T) {
			got, err := countsetbits.CountSetBits(c.N)
			moreCheck(t, "CountSetBits", got, err, c.Expected)
		})
	}
	for _, c := range f.IsPowerOfTwo {
		t.Run(fmt.Sprintf("is_power_of_two/%d", c.N), func(t *testing.T) {
			if got := poweroftwo.IsPowerOfTwo(c.N); got != c.Expected {
				t.Errorf("IsPowerOfTwo = %v, want %v", got, c.Expected)
			}
		})
	}
	for _, c := range f.SingleNumber {
		t.Run(fmt.Sprintf("single_number/%v", c.Array), func(t *testing.T) {
			got, err := singlenumber.SingleNumber(c.Array)
			moreCheck(t, "SingleNumber", got, err, c.Expected)
		})
	}
	for _, c := range f.BitmaskSubsets {
		t.Run(fmt.Sprintf("bitmask_subsets/%d_items", len(c.Items)), func(t *testing.T) {
			got, err := bitmasksubsets.BitmaskSubsets(c.Items)
			moreCheck(t, "BitmaskSubsets", got, err, c.Expected)
		})
	}
}
