// Package minimumwindowsubstring finds the shortest substring that contains
// every character of a pattern (with multiplicity), with an expand/shrink
// sliding window.
//
// Author: Animesh Kumar Dubey
package minimumwindowsubstring

// MinimumWindowSubstring returns the shortest substring of s that contains
// every character of t at least as many times as t does; the LEFTMOST one
// among the shortest; "" if there is none or t is empty. Comparison is by
// byte, case-sensitive.
//
// need[ch] counts how many more copies of ch the window still needs
// (negative = surplus), and missing is the total still needed. Move the right
// end forward one byte at a time; whenever missing reaches 0 the window is
// valid, so shrink it from the left as long as it stays valid, recording it
// if it is strictly shorter than the best (strict keeps the leftmost).
// Removing a byte that was needed (need goes back above 0) makes the window
// invalid again and the right end resumes.
//
// Complexity: O(len(s) + len(t)) time (each index enters and leaves the
// window once), O(1) space (a 256-entry table).
func MinimumWindowSubstring(s, t string) string {
	if t == "" {
		return ""
	}
	var need [256]int
	for i := 0; i < len(t); i++ {
		need[t[i]]++
	}
	missing := len(t)
	left, bestStart, bestLen := 0, 0, -1
	for right := 0; right < len(s); right++ {
		if need[s[right]] > 0 {
			missing-- // this copy was still needed
		}
		need[s[right]]--
		for missing == 0 {
			if bestLen < 0 || right-left+1 < bestLen {
				bestStart, bestLen = left, right-left+1
			}
			need[s[left]]++
			if need[s[left]] > 0 {
				missing++ // we just gave away a needed copy
			}
			left++
		}
	}
	if bestLen < 0 {
		return ""
	}
	return s[bestStart : bestStart+bestLen]
}
