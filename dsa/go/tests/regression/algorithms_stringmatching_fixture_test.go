//go:build regression

// Regression tests: algorithms stringmatching fixture.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"encoding/json"
	"fmt"
	"testing"

	"tutorials/dsa/algorithms/stringmatching/kmp"
	"tutorials/dsa/algorithms/stringmatching/manacher"
	"tutorials/dsa/algorithms/stringmatching/naive"
	"tutorials/dsa/algorithms/stringmatching/rabinkarp"
	"tutorials/dsa/algorithms/stringmatching/zalgorithm"
)

// moreStringSearchers are the four searches that share the "search" key.
var moreStringSearchers = []struct {
	name   string
	search func(text, pattern string) ([]int, error)
}{
	{"NaiveSearch", naive.NaiveSearch},
	{"KMPSearch", kmp.KMPSearch},
	{"RabinKarpSearch", rabinkarp.RabinKarpSearch},
	{"ZSearch", zalgorithm.ZSearch},
}

// TestMoreFixtureStringMatching runs algorithms/stringmatching.json: every
// "search" case against all four searches, plus the prefix function, the
// Rabin-Karp hash, the Z-array and Manacher.
func TestMoreFixtureStringMatching(t *testing.T) {
	var f struct {
		Search []struct {
			Name     string          `json:"name"`
			Text     string          `json:"text"`
			Pattern  string          `json:"pattern"`
			Expected json.RawMessage `json:"expected"`
		} `json:"search"`
		PrefixFunction []struct {
			Pattern  string `json:"pattern"`
			Expected []int  `json:"expected"`
		} `json:"prefix_function"`
		RabinKarpHash []struct {
			Text     string `json:"text"`
			Expected int64  `json:"expected"`
		} `json:"rabin_karp_hash"`
		ZArray []struct {
			Text     string `json:"text"`
			Expected []int  `json:"expected"`
		} `json:"z_array"`
		Manacher []struct {
			Text     string `json:"text"`
			Expected string `json:"expected"`
		} `json:"manacher"`
	}
	loadFixture(t, "algorithms/stringmatching.json", &f)
	if len(f.Search) == 0 || len(f.PrefixFunction) == 0 || len(f.RabinKarpHash) == 0 || len(f.ZArray) == 0 || len(f.Manacher) == 0 {
		t.Fatal("algorithms/stringmatching.json is missing a key")
	}

	for _, c := range f.Search {
		t.Run("search/"+c.Name, func(t *testing.T) {
			for _, s := range moreStringSearchers {
				got, err := s.search(c.Text, c.Pattern)
				moreCheck(t, s.name, got, err, c.Expected)
			}
		})
	}
	for _, c := range f.PrefixFunction {
		t.Run(fmt.Sprintf("prefix_function/%q", c.Pattern), func(t *testing.T) {
			assertJSONEqual(t, "PrefixFunction", kmp.PrefixFunction(c.Pattern), c.Expected)
		})
	}
	for _, c := range f.RabinKarpHash {
		t.Run(fmt.Sprintf("rabin_karp_hash/%q", c.Text), func(t *testing.T) {
			if got := rabinkarp.RabinKarpHash(c.Text); got != c.Expected {
				t.Errorf("RabinKarpHash = %d, want %d", got, c.Expected)
			}
		})
	}
	for _, c := range f.ZArray {
		t.Run(fmt.Sprintf("z_array/%q", c.Text), func(t *testing.T) {
			assertJSONEqual(t, "ZArray", zalgorithm.ZArray(c.Text), c.Expected)
		})
	}
	for _, c := range f.Manacher {
		t.Run(fmt.Sprintf("manacher/%q", c.Text), func(t *testing.T) {
			if got := manacher.Manacher(c.Text); got != c.Expected {
				t.Errorf("Manacher = %q, want %q", got, c.Expected)
			}
		})
	}
}
