// Unit tests for minimum_window.go in the minimumwindowsubstring package.
//
// Author: Animesh Kumar Dubey

package minimumwindowsubstring

import "testing"

func TestMinimumWindowSubstring(t *testing.T) {
	cases := []struct{ s, t, want string }{
		{"ADOBECODEBANC", "ABC", "BANC"},
		{"a", "a", "a"},
		{"a", "aa", ""}, // multiplicity matters
		{"aa", "aa", "aa"},
		{"abc", "", ""},
		{"", "a", ""},
		{"aAbB", "ab", "aAb"}, // case-sensitive
		{"abcab", "ab", "ab"}, // leftmost of the shortest
		{"bba", "ab", "ba"},
		{"xyz", "q", ""},
	}
	for _, c := range cases {
		if got := MinimumWindowSubstring(c.s, c.t); got != c.want {
			t.Errorf("MinimumWindowSubstring(%q, %q) = %q, want %q", c.s, c.t, got, c.want)
		}
	}
}
