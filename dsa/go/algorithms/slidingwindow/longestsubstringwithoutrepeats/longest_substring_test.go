// Unit tests for longest_substring.go in the longestsubstringwithoutrepeats
// package.
//
// Author: Animesh Kumar Dubey

package longestsubstringwithoutrepeats

import "testing"

func TestLongestSubstringWithoutRepeats(t *testing.T) {
	cases := map[string]string{
		"":         "",
		"a":        "a",
		"abcabcbb": "abc",
		"bbbbb":    "b",
		"pwwkew":   "wke", // not "kew": leftmost on ties
		"aab":      "ab",
		"abba":     "ab", // start must not move backwards
		"dvdf":     "vdf",
		"abcdef":   "abcdef",
		"aA":       "aA", // case-sensitive
		"a b a":    "a b",
	}
	for in, want := range cases {
		if got := LongestSubstringWithoutRepeats(in); got != want {
			t.Errorf("LongestSubstringWithoutRepeats(%q) = %q, want %q", in, got, want)
		}
	}
}
