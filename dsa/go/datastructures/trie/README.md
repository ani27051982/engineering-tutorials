# Trie (prefix tree) (Go)

Package `tutorials/dsa/datastructures/trie`, file `trie.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./datastructures/trie/demo
```

## What it is

A tree of characters for storing strings. Each edge is one character, the
path from the root to a node spells a prefix, and a node is marked when a
stored word ends there. Words sharing a prefix share its nodes:

```
insert: tea, ten, team, to
root
 └ t
   ├ e
   │ ├ a*        (* = a word ends here)
   │ │ └ m*
   │ └ n*
   └ o*
```

Any ASCII character can be stored (children are a `map[byte]*node`, not an
array of 26), and the empty string is a valid word (stored at the root).

## How it works

* **Insert**: walk the word from the root, creating missing children; mark
  the last node. Every node also counts the stored words passing through it
  (`words`), incremented along the path for a new word.
* **Search / StartsWith**: walk the string; `Search` needs the final node to
  be marked, `StartsWith` needs some stored word below it (so on an empty
  trie even `""` is false).
* **CountPrefix**: the final node's `words` counter, O(L).
* **Autocomplete**: walk to the prefix node, then a depth-first walk that
  visits children in byte order. A word sorts before all words it is a
  prefix of, so this yields ASCII order directly (`"Band" < "b" < "ban"`).
* **Delete**: decrement the counters along the path and **prune** the first
  node whose counter reaches zero (its whole branch is dead). Afterwards
  every node lies on the path of a stored word, so
  `NodeCount() == 1 + number of distinct non-empty prefixes`.

## Complexity

`L` = length of the word or prefix, `k` = size of the subtree under a prefix.

| Operation | Time |
|---|---|
| `Insert`, `Search`, `StartsWith`, `CountPrefix`, `Delete` | O(L) |
| `Autocomplete` | O(L + k log σ) (σ = children per node, sorted) |
| `Size` | O(1) |
| `NodeCount` | O(nodes) |

Space: O(total characters) in the worst case, less when prefixes are shared.

## When to use it

* Autocomplete, spell checkers, prefix counting ("how many words start
  with..."), word games (Boggle), IP routing tables (binary tries).
* Not when you only need exact lookups: a hash map is simpler and uses less
  memory. Not for very large alphabets with few shared prefixes (most nodes
  hold one child; consider a radix tree).

## API

```go
func New() *Trie
(t) Insert(word string) bool       // true if new
(t) Search(word string) bool
(t) StartsWith(prefix string) bool
(t) CountPrefix(prefix string) int // CountPrefix("") == Size()
(t) Autocomplete(prefix string) []string // ASCII-sorted, never nil
(t) Delete(word string) bool       // prunes dead nodes
(t) Size() int
(t) NodeCount() int                // root included
```

## Usage

```go
tr := trie.New()
for _, w := range []string{"tea", "ten", "team", "to"} {
    tr.Insert(w)
}
fmt.Println(tr.Autocomplete("te")) // [tea team ten]
tr.Delete("team")
fmt.Println(tr.StartsWith("team")) // false: the "m" node was pruned
```

## Common mistakes

* **Delete that only clears the word flag**: dead branches remain, and
  `StartsWith("appl")` stays true after deleting "apply".
* **Pruning too much**: deleting "an" must keep "ant".
* **An array of 26 children**: breaks on uppercase or punctuation.
* **Iterating a Go map for autocomplete without sorting**: map order is
  random, so the output would be too.
* **Treating `StartsWith("")` as always true**: it is true only if at least
  one word is stored.

## Related lessons

* `datastructures/hashtable`: exact-match maps.
* `datastructures/string`: `LongestCommonPrefix` is the depth of the trie's
  single-child path from the root.
* `algorithms/stringmatching`: searching for patterns inside one long text.
