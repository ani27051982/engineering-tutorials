// Unit tests for valid_palindrome.go in the validpalindrome package.
//
// Author: Animesh Kumar Dubey

package validpalindrome

import "testing"

func TestIsPalindrome(t *testing.T) {
	cases := map[string]bool{
		"A man, a plan, a canal: Panama": true,
		"race a car":                     false,
		"":                               true,
		" ":                              true,
		"No 'x' in Nixon":                true,
		"ab":                             false,
		"0P":                             false, // digits and letters are distinct
		"été":                            true,  // non-ASCII skipped: compares "t" only
	}
	for text, want := range cases {
		if got := IsPalindrome(text); got != want {
			t.Errorf("IsPalindrome(%q) = %v, want %v", text, got, want)
		}
	}
}
