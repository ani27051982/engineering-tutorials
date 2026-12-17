// Package zalgorithm computes the Z-array of a string in linear time and
// uses it for pattern search.
//
// Author: Animesh Kumar Dubey
package zalgorithm

import "errors"

// ErrEmptyPattern is returned for an empty pattern.
var ErrEmptyPattern = errors.New("pattern must not be empty")

// ZArray returns z, where z[i] is the length of the longest common prefix of
// s and s[i:]. By this definition z[0] = len(s) (some texts set it to 0).
// "" gives an empty, non-nil slice. For "aabxaab": [7 1 0 0 3 1 0].
//
// [left, right) is the rightmost window found so far that matches a prefix
// of s. For i inside it, s[i:right] equals s[i-left:right-left], so z[i] is
// at least min(right-i, z[i-left]) without any comparison; only characters
// beyond right are compared, and each comparison that succeeds pushes right
// forward. right never moves back, so the total work is linear.
//
// Complexity: O(n) time and space.
func ZArray(s string) []int {
	n := len(s)
	z := make([]int, n)
	if n == 0 {
		return z
	}
	z[0] = n
	left, right := 0, 0
	for i := 1; i < n; i++ {
		if i < right {
			z[i] = min(right-i, z[i-left]) // reuse what the window already proves
		}
		for i+z[i] < n && s[z[i]] == s[i+z[i]] {
			z[i]++
		}
		if i+z[i] > right {
			left, right = i, i+z[i]
		}
	}
	return z
}

// ZSearch returns every start index (ascending, overlapping matches
// included) where pattern occurs in text; see the naive lesson for the
// shared contract.
//
// Compute the Z-array of pattern + text. A position i >= m of the
// concatenation with z[i] >= m starts a copy of the whole pattern, i.e. a
// match at text index i - m. The textbook version puts a separator such as
// '$' between the two strings so z can never exceed m; that breaks when the
// text itself contains '$', so this version uses no separator and tests
// z[i] >= m instead of z[i] == m, which is correct for any bytes.
//
// Complexity: O(n + m) time and space.
func ZSearch(text, pattern string) ([]int, error) {
	if pattern == "" {
		return nil, ErrEmptyPattern
	}
	m, n := len(pattern), len(text)
	z := ZArray(pattern + text)
	out := []int{}
	for i := m; i+m <= m+n; i++ { // window [i, i+m) must lie inside the text part
		if z[i] >= m {
			out = append(out, i-m)
		}
	}
	return out, nil
}
