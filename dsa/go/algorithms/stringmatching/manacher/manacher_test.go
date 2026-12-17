// Unit tests for manacher.go in the manacher package.
//
// Author: Animesh Kumar Dubey

package manacher

import (
	"math/rand"
	"testing"
)

func TestManacher(t *testing.T) {
	cases := map[string]string{
		"":                 "",
		"a":                "a",
		"babad":            "bab", // leftmost of bab / aba
		"cbbd":             "bb",  // even length
		"forgeeksskeegfor": "geeksskeeg",
		"abacdfgdcaba":     "aba",
		"aaaa":             "aaaa",
		"abcde":            "a",
		"Aa":               "A", // case-sensitive
		"racecar":          "racecar",
	}
	for in, want := range cases {
		if got := Manacher(in); got != want {
			t.Errorf("Manacher(%q) = %q, want %q", in, got, want)
		}
	}
}

// bruteLongestPalindrome checks every substring, longest first, leftmost first.
func bruteLongestPalindrome(s string) string {
	for length := len(s); length > 0; length-- {
		for i := 0; i+length <= len(s); i++ {
			sub, ok := s[i:i+length], true
			for a, b := 0, length-1; a < b; a, b = a+1, b-1 {
				if sub[a] != sub[b] {
					ok = false
					break
				}
			}
			if ok {
				return sub
			}
		}
	}
	return ""
}

func TestManacherMatchesBruteForce(t *testing.T) {
	rng := rand.New(rand.NewSource(23))
	for trial := 0; trial < 500; trial++ {
		b := make([]byte, rng.Intn(20))
		for i := range b {
			b[i] = "abc"[rng.Intn(3)]
		}
		s := string(b)
		if got, want := Manacher(s), bruteLongestPalindrome(s); got != want {
			t.Fatalf("Manacher(%q) = %q, want %q", s, got, want)
		}
	}
}
