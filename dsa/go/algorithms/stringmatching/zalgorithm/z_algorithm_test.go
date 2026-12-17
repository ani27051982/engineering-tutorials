// Unit tests for z_algorithm.go in the zalgorithm package.
//
// Author: Animesh Kumar Dubey

package zalgorithm

import (
	"errors"
	"slices"
	"testing"
)

func TestZArray(t *testing.T) {
	cases := map[string][]int{
		"":             {},
		"a":            {1},
		"aaaaa":        {5, 4, 3, 2, 1},
		"aabxaab":      {7, 1, 0, 0, 3, 1, 0},
		"abacaba":      {7, 0, 1, 0, 3, 0, 1},
		"aabcaabxaaaz": {12, 1, 0, 0, 3, 1, 0, 0, 2, 2, 1, 0},
	}
	for in, want := range cases {
		if got := ZArray(in); got == nil || !slices.Equal(got, want) {
			t.Errorf("ZArray(%q) = %v, want %v", in, got, want)
		}
	}
}

func TestZSearch(t *testing.T) {
	cases := []struct {
		text, pattern string
		want          []int
	}{
		{"ABABDABACDABABCABAB", "ABABCABAB", []int{10}},
		{"aaaaa", "aa", []int{0, 1, 2, 3}},
		{"aabaabaaab", "aabaa", []int{0, 3}},
		{"same", "same", []int{0}},
		{"ab", "abc", []int{}},
		{"", "a", []int{}},
		{"a$b$a$b", "a$b", []int{0, 4}}, // '$' in the text is fine: no separator
		{"aaa", "a", []int{0, 1, 2}},
	}
	for _, c := range cases {
		got, err := ZSearch(c.text, c.pattern)
		if err != nil || got == nil || !slices.Equal(got, c.want) {
			t.Errorf("ZSearch(%q, %q) = %v, %v; want %v", c.text, c.pattern, got, err, c.want)
		}
	}
	if _, err := ZSearch("abc", ""); !errors.Is(err, ErrEmptyPattern) {
		t.Errorf("empty pattern: error = %v", err)
	}
}
