// Unit tests for lcs.go in the longestcommonsubsequence package.
//
// Author: Animesh Kumar Dubey

package longestcommonsubsequence

import "testing"

func TestLCS(t *testing.T) {
	cases := []struct {
		a, b string
		want int
	}{
		{"abcde", "ace", 3}, {"abc", "def", 0}, {"", "abc", 0},
		{"AGGTAB", "GXTXAYB", 4}, {"same", "same", 4},
		{"héllo", "hello", 4}, // runes, not bytes: é is one element
	}
	for _, c := range cases {
		if got := LCS(c.a, c.b); got != c.want {
			t.Errorf("LCS(%q, %q) = %d, want %d", c.a, c.b, got, c.want)
		}
	}
}
