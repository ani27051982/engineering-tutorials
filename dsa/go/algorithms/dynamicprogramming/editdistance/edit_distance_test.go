// Unit tests for edit_distance.go in the editdistance package.
//
// Author: Animesh Kumar Dubey

package editdistance

import "testing"

func TestEditDistance(t *testing.T) {
	cases := []struct {
		a, b string
		want int
	}{
		{"kitten", "sitting", 3},
		{"", "", 0},
		{"", "abc", 3}, // first row must be 0..n
		{"abc", "", 3}, // first column must be 0..m
		{"abc", "abc", 0},
		{"A", "a", 1}, // case-sensitive
		{"a", "b", 1}, // substitution costs 1, not 2
		{"ab", "ba", 2},
		{"flaw", "lawn", 2},
		{"intention", "execution", 5},
	}
	for _, c := range cases {
		if got := EditDistance(c.a, c.b); got != c.want {
			t.Errorf("EditDistance(%q, %q) = %d, want %d", c.a, c.b, got, c.want)
		}
		if got := EditDistance(c.b, c.a); got != c.want {
			t.Errorf("EditDistance(%q, %q) = %d, want %d (symmetry)", c.b, c.a, got, c.want)
		}
	}
}
