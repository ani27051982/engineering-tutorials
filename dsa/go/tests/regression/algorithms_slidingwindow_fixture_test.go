//go:build regression

// Regression tests: algorithms slidingwindow fixture.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"encoding/json"
	"fmt"
	"testing"

	"tutorials/dsa/algorithms/slidingwindow/longestsubstringwithoutrepeats"
	"tutorials/dsa/algorithms/slidingwindow/maxsumsubarray"
	"tutorials/dsa/algorithms/slidingwindow/minimumwindowsubstring"
)

// TestMoreFixtureSlidingWindow runs algorithms/slidingwindow.json, one
// section per algorithm folder.
func TestMoreFixtureSlidingWindow(t *testing.T) {
	var f struct {
		MaxSumSubarray []struct {
			Name     string          `json:"name"`
			Array    []int           `json:"array"`
			K        int             `json:"k"`
			Expected json.RawMessage `json:"expected"`
		} `json:"max_sum_subarray"`
		LongestSubstring []struct {
			Text      string `json:"text"`
			Length    int    `json:"length"`
			Substring string `json:"substring"`
		} `json:"longest_substring_without_repeats"`
		MinimumWindow []struct {
			S        string `json:"s"`
			T        string `json:"t"`
			Expected string `json:"expected"`
		} `json:"minimum_window_substring"`
	}
	loadFixture(t, "algorithms/slidingwindow.json", &f)
	if len(f.MaxSumSubarray) == 0 || len(f.LongestSubstring) == 0 || len(f.MinimumWindow) == 0 {
		t.Fatal("algorithms/slidingwindow.json is missing a key")
	}

	for _, c := range f.MaxSumSubarray {
		t.Run("max_sum_subarray/"+c.Name, func(t *testing.T) {
			got, err := maxsumsubarray.MaxSumSubarray(c.Array, c.K)
			moreCheck(t, "MaxSumSubarray", got, err, c.Expected)
		})
	}
	for _, c := range f.LongestSubstring {
		t.Run(fmt.Sprintf("longest_substring_without_repeats/%q", c.Text), func(t *testing.T) {
			got := longestsubstringwithoutrepeats.LongestSubstringWithoutRepeats(c.Text)
			if got != c.Substring || len(got) != c.Length {
				t.Errorf("got %q (length %d), want %q (length %d)", got, len(got), c.Substring, c.Length)
			}
		})
	}
	for _, c := range f.MinimumWindow {
		t.Run(fmt.Sprintf("minimum_window_substring/%q/%q", c.S, c.T), func(t *testing.T) {
			if got := minimumwindowsubstring.MinimumWindowSubstring(c.S, c.T); got != c.Expected {
				t.Errorf("got %q, want %q", got, c.Expected)
			}
		})
	}
}
