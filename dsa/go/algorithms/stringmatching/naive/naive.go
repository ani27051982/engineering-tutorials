// Package naive finds every occurrence of a pattern in a text by trying
// each start position: the baseline for the faster string-matching lessons.
//
// Author: Animesh Kumar Dubey
package naive

import "errors"

// ErrEmptyPattern is returned for an empty pattern (it would match at every
// position, which is almost always a caller bug).
var ErrEmptyPattern = errors.New("pattern must not be empty")

// NaiveSearch returns every start index (0-based, ascending) where pattern
// occurs in text, overlapping matches included ("aa" occurs in "aaa" at 0
// and 1). A pattern longer than the text gives an empty, non-nil slice.
// Comparison is byte by byte.
//
// Try every start i from 0 to len(text)-len(pattern) INCLUSIVE and compare
// the window with the pattern, stopping at the first mismatch.
//
// Complexity: O(n*m) time worst case (e.g. "aaaa...ab" in "aaaa...a"), O(1)
// extra space besides the output.
func NaiveSearch(text, pattern string) ([]int, error) {
	if pattern == "" {
		return nil, ErrEmptyPattern
	}
	n, m := len(text), len(pattern)
	out := []int{}
	for i := 0; i <= n-m; i++ { // <=: the last possible start is n-m
		j := 0
		for j < m && text[i+j] == pattern[j] {
			j++
		}
		if j == m {
			out = append(out, i)
		}
	}
	return out, nil
}
