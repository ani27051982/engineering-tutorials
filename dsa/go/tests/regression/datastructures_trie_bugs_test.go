//go:build regression

// Regression tests: datastructures trie bugs.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"slices"
	"testing"

	"tutorials/dsa/datastructures/trie"
)

// Named bug regressions for the trie.

// Bug (trie_delete_prunes_dead_branches): Delete only cleared the word flag,
// so the nodes of "apply" stayed and StartsWith("appl") was still true.
func TestDSTrieDeletePrunesDeadBranches(t *testing.T) {
	tr := trie.New()
	tr.Insert("app")
	tr.Insert("apply")
	before := tr.NodeCount()
	tr.Delete("apply")
	if tr.StartsWith("appl") || tr.NodeCount() != before-2 {
		t.Fatalf("after Delete(apply): StartsWith(appl)=%v NodeCount=%d (was %d)", tr.StartsWith("appl"), tr.NodeCount(), before)
	}
	if !tr.Search("app") {
		t.Fatal("Delete(apply) removed app")
	}
}

// Bug (trie_delete_prefix_word_keeps_longer_words): deleting "an" pruned
// the shared nodes and lost "ant".
func TestDSTrieDeletePrefixWordKeepsLongerWords(t *testing.T) {
	tr := trie.New()
	tr.Insert("an")
	tr.Insert("ant")
	if !tr.Delete("an") {
		t.Fatal("Delete(an) = false")
	}
	if tr.Search("an") || !tr.Search("ant") || !slices.Equal(tr.Autocomplete("a"), []string{"ant"}) {
		t.Fatalf("after Delete(an): Search(an)=%v Search(ant)=%v Autocomplete(a)=%v", tr.Search("an"), tr.Search("ant"), tr.Autocomplete("a"))
	}
}

// Bug (trie_empty_string_word): the empty string is a word stored at the
// root; StartsWith("") on an empty trie is false (no word exists).
func TestDSTrieEmptyStringWord(t *testing.T) {
	tr := trie.New()
	if tr.StartsWith("") || tr.Search("") {
		t.Fatal("empty trie claims to hold the empty prefix")
	}
	if !tr.Insert("") || tr.Insert("") || !tr.Search("") || tr.Size() != 1 || tr.NodeCount() != 1 {
		t.Fatalf("inserting \"\": size %d nodes %d", tr.Size(), tr.NodeCount())
	}
	tr.Insert("a")
	if got := tr.Autocomplete(""); !slices.Equal(got, []string{"", "a"}) {
		t.Fatalf("Autocomplete(\"\") = %q", got)
	}
	if !tr.Delete("") || tr.Search("") || !tr.Search("a") || tr.CountPrefix("") != 1 {
		t.Fatal("Delete(\"\") broke the trie")
	}
}
