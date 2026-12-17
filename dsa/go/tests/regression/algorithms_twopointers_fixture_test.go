//go:build regression

// Regression tests: algorithms twopointers fixture.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"fmt"
	"testing"

	"tutorials/dsa/algorithms/twopointers/containerwithmostwater"
	"tutorials/dsa/algorithms/twopointers/pairsum"
	"tutorials/dsa/algorithms/twopointers/removeduplicates"
	"tutorials/dsa/algorithms/twopointers/validpalindrome"
)

// TestFixtureTwoPointers runs algorithms/twopointers.json, one section per
// algorithm folder.
func TestFixtureTwoPointers(t *testing.T) {
	var f struct {
		PairSum []struct {
			Array    []int `json:"array"`
			Target   int   `json:"target"`
			Expected []int `json:"expected"`
		} `json:"pair_sum"`
		RemoveDuplicates []struct {
			Array    []int `json:"array"`
			Expected []int `json:"expected"`
		} `json:"remove_duplicates"`
		IsPalindrome []struct {
			Text     string `json:"text"`
			Expected bool   `json:"expected"`
		} `json:"is_palindrome"`
		MaxArea []struct {
			Heights  []int `json:"heights"`
			Expected int   `json:"expected"`
		} `json:"max_area"`
	}
	loadFixture(t, "algorithms/twopointers.json", &f)

	for _, c := range f.PairSum {
		t.Run(fmt.Sprintf("pair_sum/%v/%d", c.Array, c.Target), func(t *testing.T) {
			assertJSONEqual(t, "PairSum", pairsum.PairSum(c.Array, c.Target), c.Expected)
		})
	}
	for _, c := range f.RemoveDuplicates {
		t.Run(fmt.Sprintf("remove_duplicates/%v", c.Array), func(t *testing.T) {
			assertJSONEqual(t, "RemoveDuplicates", removeduplicates.RemoveDuplicates(c.Array), c.Expected)
		})
	}
	for _, c := range f.IsPalindrome {
		t.Run(fmt.Sprintf("is_palindrome/%q", c.Text), func(t *testing.T) {
			if got := validpalindrome.IsPalindrome(c.Text); got != c.Expected {
				t.Errorf("IsPalindrome = %v, want %v", got, c.Expected)
			}
		})
	}
	for _, c := range f.MaxArea {
		t.Run(fmt.Sprintf("max_area/%v", c.Heights), func(t *testing.T) {
			if got := containerwithmostwater.MaxArea(c.Heights); got != c.Expected {
				t.Errorf("MaxArea = %d, want %d", got, c.Expected)
			}
		})
	}
}
