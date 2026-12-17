// Unit tests for trie.go in the trie package.
//
// Author: Animesh Kumar Dubey

package trie

import (
	"math/rand"
	"slices"
	"strings"
	"testing"
)

// checkTrieInvariants verifies the word counters and that no dead node
// survives (every non-root node has words >= 1).
func checkTrieInvariants(t *testing.T, tr *Trie) {
	t.Helper()
	var check func(n *node, isRoot bool) int
	check = func(n *node, isRoot bool) int {
		total := 0
		if n.isWord {
			total = 1
		}
		for _, c := range n.children {
			total += check(c, false)
		}
		if total != n.words {
			t.Fatalf("node counter %d, counted %d words below", n.words, total)
		}
		if !isRoot && total == 0 {
			t.Fatal("a dead node was not pruned")
		}
		return total
	}
	check(tr.root, true)
}

// distinctPrefixes counts the distinct non-empty prefixes of words.
func distinctPrefixes(words map[string]bool) int {
	prefixes := map[string]bool{}
	for w := range words {
		for i := 1; i <= len(w); i++ {
			prefixes[w[:i]] = true
		}
	}
	return len(prefixes)
}

func TestTrieEmpty(t *testing.T) {
	tr := New()
	if tr.Size() != 0 || tr.NodeCount() != 1 || tr.StartsWith("") || tr.Search("") || tr.CountPrefix("") != 0 {
		t.Fatal("fresh trie state")
	}
	if got := tr.Autocomplete(""); got == nil || len(got) != 0 {
		t.Fatalf("Autocomplete = %#v", got)
	}
	if tr.Delete("x") || tr.Delete("") {
		t.Fatal("Delete on empty trie")
	}
}

func TestTrieInsertSearchPrefix(t *testing.T) {
	tr := New()
	for _, w := range []string{"car", "card", "care", "cat", "dog"} {
		if !tr.Insert(w) {
			t.Fatalf("Insert(%q) = false", w)
		}
	}
	if tr.Insert("car") || tr.Size() != 5 {
		t.Fatal("duplicate insert")
	}
	if !tr.Search("car") || tr.Search("ca") || tr.Search("cards") {
		t.Fatal("Search")
	}
	if !tr.StartsWith("ca") || tr.StartsWith("cb") || tr.CountPrefix("car") != 3 || tr.CountPrefix("") != 5 {
		t.Fatal("prefix queries")
	}
	checkTrieInvariants(t, tr)
}

func TestTrieAutocompleteIsASCIISorted(t *testing.T) {
	tr := New()
	for _, w := range []string{"ban", "Band", "b", "banana", "Bandit", "bz", "a"} {
		tr.Insert(w)
	}
	if got := tr.Autocomplete(""); !slices.Equal(got, []string{"Band", "Bandit", "a", "b", "ban", "banana", "bz"}) {
		t.Fatalf("Autocomplete(\"\") = %v", got)
	}
	if got := tr.Autocomplete("ban"); !slices.Equal(got, []string{"ban", "banana"}) {
		t.Fatalf("Autocomplete(ban) = %v", got)
	}
	if got := tr.Autocomplete("x"); len(got) != 0 {
		t.Fatalf("Autocomplete(x) = %v", got)
	}
}

func TestTrieDeletePrunes(t *testing.T) {
	tr := New()
	for _, w := range []string{"app", "apple", "apply"} {
		tr.Insert(w)
	}
	nodes := tr.NodeCount() // root + a ap app appl apple apply
	if nodes != 7 {
		t.Fatalf("NodeCount = %d, want 7", nodes)
	}
	tr.Delete("apple")
	if tr.NodeCount() != 6 || !tr.StartsWith("appl") {
		t.Fatalf("after Delete(apple): NodeCount %d", tr.NodeCount())
	}
	tr.Delete("apply")
	if tr.NodeCount() != 4 || tr.StartsWith("appl") || !tr.Search("app") {
		t.Fatalf("after Delete(apply): NodeCount %d", tr.NodeCount())
	}
	tr.Delete("app")
	if tr.NodeCount() != 1 || tr.Size() != 0 {
		t.Fatalf("after deleting everything: NodeCount %d size %d", tr.NodeCount(), tr.Size())
	}
	checkTrieInvariants(t, tr)
}

// TestTrieRandomAgainstSet compares against a set of words with seeded
// random inserts and deletes over a small alphabet (lots of shared
// prefixes).
func TestTrieRandomAgainstSet(t *testing.T) {
	rng := rand.New(rand.NewSource(6))
	tr := New()
	set := map[string]bool{}
	randomWord := func() string {
		var b strings.Builder
		for i := rng.Intn(5); i > 0; i-- {
			b.WriteByte("abAB"[rng.Intn(4)])
		}
		return b.String()
	}
	for step := 0; step < 3000; step++ {
		w := randomWord()
		if rng.Intn(2) == 0 {
			if tr.Insert(w) == set[w] {
				t.Fatalf("Insert(%q)", w)
			}
			set[w] = true
		} else {
			if tr.Delete(w) != set[w] {
				t.Fatalf("Delete(%q)", w)
			}
			delete(set, w)
		}
		checkTrieInvariants(t, tr)
		p := randomWord()
		count := 0
		for s := range set {
			if strings.HasPrefix(s, p) {
				count++
			}
		}
		if tr.CountPrefix(p) != count || tr.StartsWith(p) != (count > 0) {
			t.Fatalf("CountPrefix(%q) = %d, want %d", p, tr.CountPrefix(p), count)
		}
	}
	if tr.Size() != len(set) || tr.NodeCount() != 1+distinctPrefixes(set) {
		t.Fatalf("size %d nodes %d, want %d and %d", tr.Size(), tr.NodeCount(), len(set), 1+distinctPrefixes(set))
	}
}
