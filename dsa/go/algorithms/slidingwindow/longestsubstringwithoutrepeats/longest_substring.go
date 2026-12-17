// Package longestsubstringwithoutrepeats finds the longest substring whose
// characters are all different, with a variable-size sliding window.
//
// Author: Animesh Kumar Dubey
package longestsubstringwithoutrepeats

// LongestSubstringWithoutRepeats returns the longest substring of s in which
// no character (byte) repeats; the LEFTMOST one when several have the
// maximum length; "" for "". Its length is len(result).
//
// The window s[start:i+1] never contains a repeat. last[ch] remembers the
// most recent index of each byte. When s[i] was last seen INSIDE the window
// (last[ch] >= start), the window must start just after that occurrence;
// an occurrence before start is irrelevant and must not move start
// backwards ("abba": at the final 'a', start is already 2, past the first
// 'a' at 0). The best is replaced only on a strictly longer window, which
// keeps the leftmost one on ties.
//
// Complexity: O(n) time, O(1) space (a 256-entry table).
func LongestSubstringWithoutRepeats(s string) string {
	var last [256]int
	for i := range last {
		last[i] = -1 // "not seen yet"
	}
	start, bestStart, bestLen := 0, 0, 0
	for i := 0; i < len(s); i++ {
		ch := s[i]
		if last[ch] >= start {
			start = last[ch] + 1
		}
		last[ch] = i
		if i-start+1 > bestLen { // strict: leftmost wins ties
			bestStart, bestLen = start, i-start+1
		}
	}
	return s[bestStart : bestStart+bestLen]
}
