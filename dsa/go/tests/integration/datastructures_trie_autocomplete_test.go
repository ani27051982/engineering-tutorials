//go:build integration

// Integration tests: datastructures trie autocomplete.
//
// Author: Animesh Kumar Dubey

package integration

import (
	"math/rand"
	"slices"
	"strings"
	"testing"

	"tutorials/dsa/algorithms/sorting/mergesort"
	"tutorials/dsa/datastructures/trie"
)

// DSTrieRandomWords returns n words over a small alphabet (so prefixes are
// shared), seeded for reproducibility.
func DSTrieRandomWords(seed int64, n int) []string {
	rng := rand.New(rand.NewSource(seed))
	words := make([]string, n)
	for i := range words {
		var b strings.Builder
		for k := rng.Intn(6); k > 0; k-- {
			b.WriteByte("abcAB"[rng.Intn(5)])
		}
		words[i] = b.String()
	}
	return words
}

// TestDSTrieAutocompleteEqualsFilteredSortedWords: autocomplete(p) must
// equal the merge-sorted distinct word list filtered by prefix p, and
// count_prefix its length, before and after deleting half the words.
func TestDSTrieAutocompleteEqualsFilteredSortedWords(t *testing.T) {
	words := DSTrieRandomWords(21, 400)
	tr := trie.New()
	set := map[string]bool{}
	for _, w := range words {
		tr.Insert(w)
		set[w] = true
	}
	check := func(stage string) {
		var distinct []string
		for w := range set {
			distinct = append(distinct, w)
		}
		sorted := mergesort.MergeSort(distinct) // byte-wise order = ASCII order
		for _, p := range append([]string{""}, DSTrieRandomWords(22, 60)...) {
			want := []string{}
			for _, w := range sorted {
				if strings.HasPrefix(w, p) {
					want = append(want, w)
				}
			}
			if got := tr.Autocomplete(p); !slices.Equal(got, want) {
				t.Fatalf("%s: Autocomplete(%q) = %v, want %v", stage, p, got, want)
			}
			if tr.CountPrefix(p) != len(want) || tr.StartsWith(p) != (len(want) > 0) {
				t.Fatalf("%s: CountPrefix(%q) = %d, want %d", stage, p, tr.CountPrefix(p), len(want))
			}
		}
	}
	check("after inserts")
	for i, w := range words {
		if i%2 == 0 && set[w] {
			tr.Delete(w)
			delete(set, w)
		}
	}
	check("after deletes")
}
