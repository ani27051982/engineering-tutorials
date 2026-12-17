// String exercises: reversing word order, anagram checking with a count table,
// run-length encoding and decoding, and longest common prefix.
//
// Author: Animesh Kumar Dubey

package string

import (
	"fmt"
	"strconv"
	"strings"
)

// ReverseWords returns the words of s in reverse order joined by single
// spaces, with no leading or trailing space. A word is a maximal run of
// characters other than ' ' (only the space separates words), so runs of
// spaces collapse: "  a  b " gives "b a".
//
// Complexity: O(n).
func ReverseWords(s string) string {
	var words []string
	for _, w := range strings.Split(s, " ") {
		if w != "" { // consecutive spaces produce empty fields: skip them
			words = append(words, w)
		}
	}
	for i, j := 0, len(words)-1; i < j; i, j = i+1, j-1 {
		words[i], words[j] = words[j], words[i]
	}
	return strings.Join(words, " ")
}

// IsAnagram reports whether a and b contain the same characters with the
// same multiplicities. It is case-sensitive and spaces and punctuation
// count: "Listen" and "silent" are NOT anagrams here.
//
// One count table (256 bytes) is incremented for a and decremented for b;
// the strings are anagrams iff every count returns to zero. That is O(n),
// against O(n log n) for sorting both.
//
// Complexity: O(n + 256).
func IsAnagram(a, b string) bool {
	if len(a) != len(b) {
		return false
	}
	var counts [256]int
	for i := 0; i < len(a); i++ {
		counts[a[i]]++
		counts[b[i]]--
	}
	for _, c := range counts {
		if c != 0 {
			return false
		}
	}
	return true
}

func isDigit(c byte) bool { return c >= '0' && c <= '9' }

// RLEEncode run-length encodes s: every run becomes its decimal count
// followed by the character, counts of 1 included, so "aaabcc" gives
// "3a1b2c" and twelve a's give "12a". Writing every count (even 1) keeps
// decoding unambiguous; a digit in s would not be, so it is rejected with
// ErrContainsDigit.
//
// Complexity: O(n).
func RLEEncode(s string) (string, error) {
	var out strings.Builder
	for i := 0; i < len(s); {
		if isDigit(s[i]) {
			return "", fmt.Errorf("%w: %q at index %d", ErrContainsDigit, s[i], i)
		}
		j := i
		for j < len(s) && s[j] == s[i] {
			j++
		}
		out.WriteString(strconv.Itoa(j - i))
		out.WriteByte(s[i])
		i = j
	}
	return out.String(), nil
}

// RLEDecode is the inverse of RLEEncode. The input must match the grammar
// ( [1-9][0-9]* non-digit )*: a count that may have several digits ("12a")
// but no leading zero and is not 0, followed by the character. A missing
// count, a zero or leading-zero count or trailing digits give
// ErrMalformedRLE. Adjacent runs of the same character are fine:
// "2a1a" gives "aaa".
//
// Complexity: O(n + length of the output).
func RLEDecode(s string) (string, error) {
	var out strings.Builder
	for i := 0; i < len(s); {
		if !isDigit(s[i]) || s[i] == '0' {
			return "", fmt.Errorf("%w: expected a count starting with 1-9 at index %d", ErrMalformedRLE, i)
		}
		j := i
		for j < len(s) && isDigit(s[j]) {
			j++
		}
		if j == len(s) {
			return "", fmt.Errorf("%w: count %s has no character", ErrMalformedRLE, s[i:])
		}
		count, err := strconv.Atoi(s[i:j])
		if err != nil { // only possible on overflow
			return "", fmt.Errorf("%w: %v", ErrMalformedRLE, err)
		}
		out.WriteString(strings.Repeat(string(s[j]), count))
		i = j + 1
	}
	return out.String(), nil
}

// LongestCommonPrefix returns the longest string that is a prefix of every
// element of strs ("" for an empty slice). Case-sensitive. The candidate
// starts as the first string and is cut down by each following one.
//
// Complexity: O(total length of strs).
func LongestCommonPrefix(strs []string) string {
	if len(strs) == 0 {
		return ""
	}
	prefix := strs[0]
	for _, s := range strs[1:] {
		k := 0
		for k < len(prefix) && k < len(s) && prefix[k] == s[k] {
			k++
		}
		prefix = prefix[:k]
	}
	return prefix
}
