// Package kmp implements Knuth-Morris-Pratt string matching: a prefix
// function computed from the pattern lets the search never move backwards in
// the text.
//
// Author: Animesh Kumar Dubey
package kmp

import "errors"

// ErrEmptyPattern is returned for an empty pattern.
var ErrEmptyPattern = errors.New("pattern must not be empty")

// PrefixFunction returns pi, where pi[i] is the length of the longest PROPER
// prefix of pattern[:i+1] that is also a suffix of it. pi[0] = 0; "" gives
// an empty, non-nil slice. For "aabaaab": [0 1 0 1 2 2 3].
//
// k is the length of the current border (prefix == suffix). To extend it
// with pattern[i]: while pattern[i] != pattern[k], fall back to the next
// shorter border, pi[k-1]; then grow by one if the characters match. Each
// step either grows k by 1 or shrinks it, so the total work is linear.
//
// Complexity: O(m) time and space.
func PrefixFunction(pattern string) []int {
	pi := make([]int, len(pattern))
	k := 0
	for i := 1; i < len(pattern); i++ {
		for k > 0 && pattern[i] != pattern[k] {
			k = pi[k-1]
		}
		if pattern[i] == pattern[k] {
			k++
		}
		pi[i] = k
	}
	return pi
}

// KMPSearch returns every start index (ascending, overlapping matches
// included) where pattern occurs in text; see the naive lesson for the
// shared contract.
//
// k counts how many pattern characters currently match the end of the text
// read so far. On a mismatch, k falls back through the prefix function
// instead of restarting, because pattern[:pi[k-1]] is already known to
// match. After a full match k falls back to pi[m-1] (not to 0) so a match
// overlapping the previous one is still found.
//
// Complexity: O(n + m) time, O(m) space.
func KMPSearch(text, pattern string) ([]int, error) {
	if pattern == "" {
		return nil, ErrEmptyPattern
	}
	pi := PrefixFunction(pattern)
	out := []int{}
	k := 0
	for i := 0; i < len(text); i++ {
		for k > 0 && text[i] != pattern[k] {
			k = pi[k-1]
		}
		if text[i] == pattern[k] {
			k++
		}
		if k == len(pattern) {
			out = append(out, i-k+1)
			k = pi[k-1] // keep the border: overlapping matches
		}
	}
	return out, nil
}
