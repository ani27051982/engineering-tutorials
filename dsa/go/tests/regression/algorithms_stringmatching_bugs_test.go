//go:build regression

// Regression tests: algorithms stringmatching bugs.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"strings"
	"testing"
	"time"

	"tutorials/dsa/algorithms/stringmatching/kmp"
	"tutorials/dsa/algorithms/stringmatching/manacher"
	"tutorials/dsa/algorithms/stringmatching/rabinkarp"
	"tutorials/dsa/algorithms/stringmatching/zalgorithm"
)

// Named bug regressions for the string-matching lessons.

// Bug: loop bound i < n - m misses a match that ends at the last character.
func TestMoreSearchFindsAMatchEndingAtTheLastCharacter(t *testing.T) {
	for _, s := range moreStringSearchers {
		got, err := s.search("xyzab", "ab")
		if err != nil || len(got) != 1 || got[0] != 3 {
			t.Errorf("%s = %v, %v; want [3]", s.name, got, err)
		}
	}
}

// Bug: resetting k to 0 after a KMP match misses overlapping matches.
func TestMoreKMPFindsOverlappingMatches(t *testing.T) {
	got, err := kmp.KMPSearch("aabaabaaab", "aabaa")
	assertJSONEqual(t, "KMPSearch", got, []int{0, 3})
	if err != nil {
		t.Error(err)
	}
}

// Bug: re-reading the text after a mismatch makes KMP quadratic on
// repetitive input.
func TestMoreKMPStaysLinearOnRepetitiveText(t *testing.T) {
	text := strings.Repeat("a", 1_000_000)
	pattern := strings.Repeat("a", 5000) + "b"
	withDeadline(t, 5*time.Second, func() string {
		if got, _ := kmp.KMPSearch(text, pattern); len(got) != 0 {
			return "unexpected match"
		}
		return ""
	})
}

// Bug: reporting hash hits without verifying them; "cavsow" and "wxuuev"
// share a hash.
func TestMoreRabinKarpVerifiesHashHits(t *testing.T) {
	got, err := rabinkarp.RabinKarpSearch("cavsowwxuuevcavsow", "wxuuev")
	assertJSONEqual(t, "RabinKarpSearch", got, []int{6})
	if err != nil {
		t.Error(err)
	}
}

// Bug: a negative remainder after removing the outgoing byte breaks the
// rolling hash; high bytes make the subtraction large.
func TestMoreRabinKarpNormalisesTheRollingSubtraction(t *testing.T) {
	text := strings.Repeat("\xff\x01", 50) + "needle"
	got, err := rabinkarp.RabinKarpSearch(text, "needle")
	assertJSONEqual(t, "RabinKarpSearch", got, []int{100})
	if err != nil {
		t.Error(err)
	}
}

// Bug: a '$' separator in the Z search breaks when the text contains '$'.
func TestMoreZSearchNeedsNoSeparator(t *testing.T) {
	got, err := zalgorithm.ZSearch("$a$a$", "$a$")
	assertJSONEqual(t, "ZSearch", got, []int{0, 2})
	if err != nil {
		t.Error(err)
	}
	if z := zalgorithm.ZArray("aaa"); z[0] != 3 {
		t.Errorf("z[0] = %d, want len(s) = 3", z[0])
	}
}

// Bug: only odd-length centres, and rightmost on ties.
func TestMoreManacherFindsEvenPalindromesAndKeepsTheLeftmost(t *testing.T) {
	for in, want := range map[string]string{"cbbd": "bb", "babad": "bab"} {
		if got := manacher.Manacher(in); got != want {
			t.Errorf("Manacher(%q) = %q, want %q", in, got, want)
		}
	}
}
