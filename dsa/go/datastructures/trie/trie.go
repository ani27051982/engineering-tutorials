// Package trie implements a prefix tree over ASCII strings: insert, search,
// prefix queries, sorted autocomplete and deletion with pruning.
//
// Each edge is labelled with one character; the path from the root to a
// node spells a prefix, and a node marked isWord ends a stored word. Words
// sharing a prefix share its nodes, so every prefix query costs O(L) in the
// prefix length, independent of how many words are stored.
//
// Author: Animesh Kumar Dubey
package trie

import "slices"

// node is one trie node. children is a map keyed by byte (not an array of
// 26), so any printable ASCII character, uppercase included, can be stored.
// words counts the stored words that pass through or end at this node.
type node struct {
	children map[byte]*node
	isWord   bool
	words    int
}

func newNode() *node { return &node{children: map[byte]*node{}} }

// Trie is a prefix tree of strings. The empty string is a valid word, stored
// at the root.
//
// Invariants:
//   - node.words == (1 if node.isWord) + sum of the children's words;
//   - every node except the root has words >= 1: Delete prunes nodes that no
//     longer lie on the path of a stored word. Hence NodeCount() is always
//     1 + the number of distinct non-empty prefixes of the stored words, and
//     a prefix is "present" exactly when its node exists.
//
// The zero value is not ready to use; call New.
type Trie struct {
	root *node
}

// New returns an empty trie (just the root node).
func New() *Trie { return &Trie{root: newNode()} }

// walk returns the node spelled by s, or nil if no stored word has s as a
// prefix.
func (t *Trie) walk(s string) *node {
	n := t.root
	for i := 0; i < len(s) && n != nil; i++ {
		n = n.children[s[i]]
	}
	return n
}

// Insert stores word and reports whether it was new. The word counters along
// the path are incremented only for a new word.
//
// Complexity: O(L), L = len(word).
func (t *Trie) Insert(word string) bool {
	if t.Search(word) {
		return false
	}
	n := t.root
	n.words++
	for i := 0; i < len(word); i++ {
		child, ok := n.children[word[i]]
		if !ok {
			child = newNode()
			n.children[word[i]] = child
		}
		child.words++
		n = child
	}
	n.isWord = true
	return true
}

// Search reports whether word itself is stored (not merely a prefix).
//
// Complexity: O(L).
func (t *Trie) Search(word string) bool {
	n := t.walk(word)
	return n != nil && n.isWord
}

// StartsWith reports whether SOME stored word starts with prefix. On an
// empty trie this is false even for "" (no word starts with anything).
//
// Complexity: O(L).
func (t *Trie) StartsWith(prefix string) bool { return t.CountPrefix(prefix) > 0 }

// CountPrefix returns the number of stored words starting with prefix;
// CountPrefix("") == Size(). The per-node word counter makes this O(L)
// instead of a walk over the whole subtree.
//
// Complexity: O(L).
func (t *Trie) CountPrefix(prefix string) int {
	if n := t.walk(prefix); n != nil {
		return n.words
	}
	return 0
}

// Autocomplete returns every stored word starting with prefix, prefix itself
// included if stored, sorted by ASCII code ("Band" < "b" < "ban"). Visiting
// the children in byte order produces that order directly, because a word
// sorts before every word it is a prefix of.
//
// Complexity: O(L + size of the subtree under the prefix), plus sorting the
// children of each visited node.
func (t *Trie) Autocomplete(prefix string) []string {
	out := []string{}
	n := t.walk(prefix)
	if n == nil {
		return out
	}
	buf := []byte(prefix) // the word spelled so far; grows and shrinks like a stack
	var collect func(*node)
	collect = func(n *node) {
		if n.isWord {
			out = append(out, string(buf))
		}
		keys := make([]byte, 0, len(n.children))
		for c := range n.children {
			keys = append(keys, c)
		}
		slices.Sort(keys) // map iteration order is random in Go
		for _, c := range keys {
			buf = append(buf, c)
			collect(n.children[c])
			buf = buf[:len(buf)-1]
		}
	}
	collect(n)
	return out
}

// Delete removes word and reports whether it was stored. It decrements the
// word counters along the path and PRUNES every node whose counter drops to
// zero: such a node no longer lies on the path of any stored word. Without
// pruning, StartsWith("appl") would still be true after deleting "apply".
// Nodes of longer words are kept: deleting "an" keeps "ant".
//
// Complexity: O(L).
func (t *Trie) Delete(word string) bool {
	if !t.Search(word) {
		return false
	}
	n := t.root
	n.words--
	for i := 0; i < len(word); i++ {
		child := n.children[word[i]]
		child.words--
		if child.words == 0 {
			delete(n.children, word[i]) // the whole branch below is dead too
			return true
		}
		n = child
	}
	n.isWord = false
	return true
}

// Size returns the number of stored words.
//
// Complexity: O(1).
func (t *Trie) Size() int { return t.root.words }

// NodeCount returns the number of nodes, root included.
//
// Complexity: O(number of nodes).
func (t *Trie) NodeCount() int {
	var count func(*node) int
	count = func(n *node) int {
		total := 1
		for _, c := range n.children {
			total += count(c)
		}
		return total
	}
	return count(t.root)
}
