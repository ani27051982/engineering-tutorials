// Package twopointers shows the two-pointer technique: two indices walk
// through a slice (from both ends towards each other, or both forwards at
// different speeds), and each step rules out at least one candidate. That
// turns many O(n^2) "check every pair" problems into a single O(n) pass.
package twopointers

// PairSum finds two positions i < j in an ascending slice with
// sorted[i] + sorted[j] == target and returns [i, j], or an empty slice.
//
// Why it is correct: if the sum is too small, sorted[i] cannot pair with
// anything at or left of j (they are all <= sorted[j]), so i can move right.
// Symmetrically, a sum that is too large rules out sorted[j].
//
// Complexity: O(n) time, O(1) space.
func PairSum(sorted []int, target int) []int {
	i, j := 0, len(sorted)-1
	for i < j {
		sum := sorted[i] + sorted[j]
		switch {
		case sum == target:
			return []int{i, j}
		case sum < target:
			i++
		default:
			j--
		}
	}
	return []int{}
}

// RemoveDuplicates returns a NEW slice with consecutive duplicates of an
// ascending slice removed, so each value appears once. The input is not
// modified.
//
// A "slow" pointer (the end of out) marks the last kept value and a "fast"
// pointer (the loop index) scans ahead for the next different value.
//
// Complexity: O(n) time, O(n) space for the result.
func RemoveDuplicates[T comparable](sorted []T) []T {
	out := make([]T, 0, len(sorted))
	for i, x := range sorted {
		if i == 0 || x != out[len(out)-1] {
			out = append(out, x)
		}
	}
	return out
}

// IsPalindrome reports whether text reads the same forwards and backwards
// when only ASCII letters and digits are considered, ignoring case. Every
// other byte (spaces, punctuation, non-ASCII) is skipped.
//
// Working on bytes is safe here: in UTF-8 every byte of a multi-byte
// character is >= 0x80, so it can never be mistaken for an ASCII letter or
// digit.
//
// Complexity: O(n) time, O(1) space.
func IsPalindrome(text string) bool {
	i, j := 0, len(text)-1
	for i < j {
		if !isASCIIAlnum(text[i]) {
			i++
			continue
		}
		if !isASCIIAlnum(text[j]) {
			j--
			continue
		}
		if toLowerASCII(text[i]) != toLowerASCII(text[j]) {
			return false
		}
		i++
		j--
	}
	return true
}

// isASCIIAlnum reports whether b is an ASCII letter or digit.
func isASCIIAlnum(b byte) bool {
	return 'a' <= b && b <= 'z' || 'A' <= b && b <= 'Z' || '0' <= b && b <= '9'
}

// toLowerASCII lower-cases an ASCII letter and leaves other bytes unchanged.
func toLowerASCII(b byte) byte {
	if 'A' <= b && b <= 'Z' {
		return b + ('a' - 'A')
	}
	return b
}

// MaxArea solves "container with most water": heights[i] is a vertical line
// at x = i; pick two lines that, with the x-axis, hold the most water, and
// return that area, (j - i) * min(heights[i], heights[j]).
//
// Start with the widest container. Moving the TALLER line inward can never
// help (width shrinks and the height is still capped by the shorter line),
// so always move the shorter one.
//
// Complexity: O(n) time, O(1) space.
func MaxArea(heights []int) int {
	i, j, best := 0, len(heights)-1, 0
	for i < j {
		best = max(best, (j-i)*min(heights[i], heights[j]))
		if heights[i] < heights[j] {
			i++
		} else {
			j--
		}
	}
	return best
}
