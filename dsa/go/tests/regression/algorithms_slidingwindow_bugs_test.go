//go:build regression

// Regression tests: algorithms slidingwindow bugs.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"testing"

	"tutorials/dsa/algorithms/slidingwindow/longestsubstringwithoutrepeats"
	"tutorials/dsa/algorithms/slidingwindow/maxsumsubarray"
	"tutorials/dsa/algorithms/slidingwindow/minimumwindowsubstring"
)

// Named bug regressions for the sliding-window lessons.

// Bug: starting the best at 0 reports 0 for all-negative input.
func TestMoreMaxSumSubarrayAllNegativeIsNegative(t *testing.T) {
	if got, err := maxsumsubarray.MaxSumSubarray([]int{-3, -7, -4}, 2); err != nil || got != -10 {
		t.Errorf("got %d, %v; want -10", got, err)
	}
}

// Bug: an off-by-one loop bound never looks at the last window.
func TestMoreMaxSumSubarrayChecksTheLastWindow(t *testing.T) {
	if got, err := maxsumsubarray.MaxSumSubarray([]int{1, 1, 1, 10}, 2); err != nil || got != 11 {
		t.Errorf("got %d, %v; want 11", got, err)
	}
}

// Bug: moving start backwards to an occurrence before the window.
func TestMoreLongestSubstringStartNeverMovesBackwards(t *testing.T) {
	if got := longestsubstringwithoutrepeats.LongestSubstringWithoutRepeats("abba"); got != "ab" {
		t.Errorf(`got %q, want "ab"`, got)
	}
}

// Bug: updating the best on >= returns a later window on ties.
func TestMoreLongestSubstringKeepsTheLeftmostOnTies(t *testing.T) {
	for in, want := range map[string]string{"pwwkew": "wke", "aab": "ab"} {
		if got := longestsubstringwithoutrepeats.LongestSubstringWithoutRepeats(in); got != want {
			t.Errorf("%q: got %q, want %q", in, got, want)
		}
	}
}

// Bug: using a set instead of counts ignores repeated characters in t.
func TestMoreMinimumWindowCountsMultiplicity(t *testing.T) {
	if got := minimumwindowsubstring.MinimumWindowSubstring("a", "aa"); got != "" {
		t.Errorf(`got %q, want ""`, got)
	}
}

// Bug: folding case.
func TestMoreMinimumWindowIsCaseSensitive(t *testing.T) {
	if got := minimumwindowsubstring.MinimumWindowSubstring("aAbB", "ab"); got != "aAb" {
		t.Errorf(`got %q, want "aAb"`, got)
	}
}
