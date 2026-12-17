//go:build integration

// Integration tests: algorithms more stringmatching agree.
//
// Author: Animesh Kumar Dubey

package integration

import (
	"math/rand"
	"slices"
	"testing"

	"tutorials/dsa/algorithms/stringmatching/kmp"
	"tutorials/dsa/algorithms/stringmatching/naive"
	"tutorials/dsa/algorithms/stringmatching/rabinkarp"
	"tutorials/dsa/algorithms/stringmatching/zalgorithm"
)

// moreRandomString returns n bytes drawn from alphabet. A small alphabet
// makes matches (and overlapping matches) frequent.
func moreRandomString(rng *rand.Rand, n int, alphabet string) string {
	b := make([]byte, n)
	for i := range b {
		b[i] = alphabet[rng.Intn(len(alphabet))]
	}
	return string(b)
}

// Naive search, KMP, Rabin-Karp and the Z search must report exactly the
// same positions on seeded random texts and patterns, including patterns
// longer than the text and alphabets with '$' and high bytes.
func TestMoreStringSearchesAgreeOnRandomStrings(t *testing.T) {
	rng := rand.New(rand.NewSource(2024))
	alphabets := []string{"ab", "abc", "a$", "\x00\xff", "abcdefghij"}
	for trial := 0; trial < 2000; trial++ {
		alphabet := alphabets[trial%len(alphabets)]
		text := moreRandomString(rng, rng.Intn(60), alphabet)
		pattern := moreRandomString(rng, 1+rng.Intn(6), alphabet)
		want, err := naive.NaiveSearch(text, pattern)
		if err != nil {
			t.Fatal(err)
		}
		others := map[string]func(string, string) ([]int, error){
			"KMPSearch":       kmp.KMPSearch,
			"RabinKarpSearch": rabinkarp.RabinKarpSearch,
			"ZSearch":         zalgorithm.ZSearch,
		}
		for name, search := range others {
			got, err := search(text, pattern)
			if err != nil || !slices.Equal(got, want) {
				t.Fatalf("%s(%q, %q) = %v, %v; naive says %v", name, text, pattern, got, err, want)
			}
		}
	}
}

// The prefix function and the Z-array describe the same borders: the
// longest proper border of s (pi[n-1]) is the largest k with z[n-k] == k.
func TestMorePrefixFunctionAndZArrayAgreeOnBorders(t *testing.T) {
	rng := rand.New(rand.NewSource(7))
	for trial := 0; trial < 1000; trial++ {
		s := moreRandomString(rng, 1+rng.Intn(30), "ab")
		n := len(s)
		pi, z := kmp.PrefixFunction(s), zalgorithm.ZArray(s)
		border := 0
		for k := n - 1; k >= 1; k-- {
			if z[n-k] == k {
				border = k
				break
			}
		}
		if pi[n-1] != border {
			t.Fatalf("%q: pi[n-1] = %d, border from Z = %d", s, pi[n-1], border)
		}
	}
}
