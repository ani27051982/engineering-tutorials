// Unit tests for naive.go in the naive package.
//
// Author: Animesh Kumar Dubey

package naive

import (
	"errors"
	"slices"
	"testing"
)

func TestNaiveSearch(t *testing.T) {
	cases := []struct {
		text, pattern string
		want          []int
	}{
		{"ABABDABACDABABCABAB", "ABABCABAB", []int{10}},
		{"aaaa", "aa", []int{0, 1, 2}}, // overlapping
		{"abc", "abc", []int{0}},       // whole text: the last start counts
		{"abc", "abcd", []int{}},       // longer than text
		{"", "a", []int{}},
		{"abc", "x", []int{}},
		{"aAa", "a", []int{0, 2}}, // case-sensitive
	}
	for _, c := range cases {
		got, err := NaiveSearch(c.text, c.pattern)
		if err != nil || got == nil || !slices.Equal(got, c.want) {
			t.Errorf("NaiveSearch(%q, %q) = %v, %v; want %v", c.text, c.pattern, got, err, c.want)
		}
	}
	if _, err := NaiveSearch("abc", ""); !errors.Is(err, ErrEmptyPattern) {
		t.Errorf("empty pattern: error = %v", err)
	}
}
