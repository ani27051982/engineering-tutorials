// Package manacher finds the longest palindromic substring in linear time
// with Manacher's algorithm.
//
// Author: Animesh Kumar Dubey
package manacher

// Manacher returns the longest palindromic substring of s (byte-wise,
// case-sensitive); the LEFTMOST one if several share the maximum length;
// "" for "".
//
// Even-length palindromes have no middle character, so work on
// t = "#s0#s1#...#" where every palindrome of s has a centre in t. p[i] is
// the radius of the longest palindrome of t centred at i; it equals the
// length of the matching palindrome in s, which starts at (i - p[i]) / 2.
//
// [center-p[center], right] is the palindrome reaching furthest right so
// far. For i inside it, the mirror position 2*center - i has the same
// surroundings, so p[i] starts at min(right - i, p[mirror]) and only
// characters beyond right are compared; right only moves forward, so the
// total work is linear. Bounds checks replace the usual ^ and $ sentinels.
//
// Complexity: O(n) time, O(n) space.
func Manacher(s string) string {
	if s == "" {
		return ""
	}
	t := make([]byte, 2*len(s)+1)
	for i := range t {
		t[i] = '#'
		if i%2 == 1 {
			t[i] = s[i/2]
		}
	}
	p := make([]int, len(t))
	center, right := 0, 0
	for i := range t {
		if i < right {
			p[i] = min(right-i, p[2*center-i])
		}
		for i-p[i]-1 >= 0 && i+p[i]+1 < len(t) && t[i-p[i]-1] == t[i+p[i]+1] {
			p[i]++
		}
		if i+p[i] > right {
			center, right = i, i+p[i]
		}
	}
	bestLen, bestStart := 0, 0
	for i, radius := range p {
		start := (i - radius) / 2
		if radius > bestLen || (radius == bestLen && start < bestStart) {
			bestLen, bestStart = radius, start
		}
	}
	return s[bestStart : bestStart+bestLen]
}
