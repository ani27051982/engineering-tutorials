// Unit tests for kmp.go in the kmp package.
//
// Author: Animesh Kumar Dubey

package kmp

import (
	"errors"
	"slices"
	"testing"
)

func TestPrefixFunction(t *testing.T) {
	cases := map[string][]int{
		"":          {},
		"a":         {0},
		"aaaa":      {0, 1, 2, 3},
		"abcd":      {0, 0, 0, 0},
		"aabaaab":   {0, 1, 0, 1, 2, 2, 3},
		"abacaba":   {0, 0, 1, 0, 1, 2, 3},
		"ABABCABAB": {0, 0, 1, 2, 0, 1, 2, 3, 4},
	}
	for in, want := range cases {
		if got := PrefixFunction(in); got == nil || !slices.Equal(got, want) {
			t.Errorf("PrefixFunction(%q) = %v, want %v", in, got, want)
		}
	}
}

func TestKMPSearch(t *testing.T) {
	cases := []struct {
		text, pattern string
		want          []int
	}{
		{"ABABDABACDABABCABAB", "ABABCABAB", []int{10}},
		{"aaaa", "aa", []int{0, 1, 2}},
		{"abababab", "abab", []int{0, 2, 4}}, // self-overlapping
		{"abc", "abc", []int{0}},
		{"ab", "abc", []int{}},
		{"aabaacaadaabaaba", "aaba", []int{0, 9, 12}},
	}
	for _, c := range cases {
		got, err := KMPSearch(c.text, c.pattern)
		if err != nil || got == nil || !slices.Equal(got, c.want) {
			t.Errorf("KMPSearch(%q, %q) = %v, %v; want %v", c.text, c.pattern, got, err, c.want)
		}
	}
	if _, err := KMPSearch("abc", ""); !errors.Is(err, ErrEmptyPattern) {
		t.Errorf("empty pattern: error = %v", err)
	}
}
