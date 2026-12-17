// Package validpalindrome checks whether a sentence is a palindrome with two
// pointers moving towards each other.
//
// Author: Animesh Kumar Dubey
package validpalindrome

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
