# Trie (R)

File: [`trie.R`](trie.R) · class `Trie` (R6)

## Concept
A **trie** (prefix tree, from re*trie*val) stores strings by their
characters: each edge is labelled with one character, so the path from the
root to a node spells a *prefix*, and a node is marked when that prefix is a
stored word. All words sharing a prefix share the nodes for it.

```
words: car, cart, care, dog      (* = stored word)
(root) ─c─ c ─a─ ca ─r─ car* ─t─ cart*
                            └─e─ care*
       ─d─ d ─o─ do ─g─ dog*
```

Each node is an environment with:
* `children`: another environment used as a hash map from character to child.
  Words may use any printable ASCII character (uppercase, digits, punctuation),
  so an array of 26 slots would not do.
* `is_word`: whether the node's prefix is a stored word.
* `words_below`: how many stored words start with the node's prefix, so
  `count_prefix` is O(L).

The empty string is a valid word, stored at the root.

## How it works
* **insert(word)**: walk the characters from the root, creating missing
  children, add 1 to `words_below` along the path, mark the last node.
* **search(word)**: walk; true only if the walk succeeds *and* the node is marked.
* **starts_with(prefix)**: true when some stored word starts with the prefix
  (`count_prefix(prefix) > 0`), so an empty trie answers `FALSE` even for `""`.
* **autocomplete(prefix)**: walk to the prefix's node, then depth-first,
  emitting a node's word before its children's and visiting children in
  character-code order. That yields the words sorted by code
  (`"Band" < "b" < "ban"`).
* **delete(word)**: if stored, subtract 1 from `words_below` along the path;
  the first node that drops to 0 no longer lies on any word's path, so cut
  it off with everything below it (**pruning**). Otherwise just unmark the
  last node. `node_count()` is therefore always 1 + the number of distinct
  non-empty prefixes of the stored words.

## Complexity
L = length of the word or prefix, k = nodes below the prefix.

| Operation | Time |
|---|---|
| `insert`, `search`, `starts_with`, `count_prefix`, `delete` | O(L) |
| `autocomplete` | O(L + k), plus sorting each visited node's child labels |
| `size`, `node_count` | O(1) |

Space: one node per distinct prefix, so shared prefixes are stored once.

## When to use / when not
* Autocomplete, spell checking, IP routing (longest-prefix match), word games,
  counting words with a given prefix.
* A [hash table](../hashtable/README.md) is simpler for exact lookups only; a
  sorted vector with binary search handles prefix ranges with less memory
  when the word list rarely changes.

## API
| Method | Returns |
|---|---|
| `insert(word)` | `TRUE` if new, `FALSE` if already stored |
| `search(word)`, `starts_with(prefix)` | `TRUE`/`FALSE` |
| `count_prefix(prefix)` | integer (`""` gives `size()`) |
| `autocomplete(prefix)` | character vector, sorted by character code |
| `delete(word)` | `TRUE` if it was stored (and is now removed, with pruning) |
| `size()`, `node_count()` | integers (`node_count` includes the root) |

Arguments must be single strings (`tutorial_value_error` otherwise).

## Usage
```r
source("load_all.R")
t <- Trie$new()
for (w in c("car", "cart", "care", "dog")) t$insert(w)
t$autocomplete("car")   # "car" "care" "cart"
t$count_prefix("ca")    # 3
t$delete("cart")        # TRUE
t$starts_with("cart")   # FALSE: the branch was pruned
t$node_count()          # 8: root c ca car care d do dog
```

## Common mistakes
* **Not pruning** on delete: `starts_with` keeps answering TRUE for the
  deleted word's prefixes.
* Pruning too much: deleting `"an"` must keep `"ant"` (the node is still on its path).
* A 26-slot child array: breaks on uppercase letters and punctuation.
* Sorting with the locale's collation (`sort()` in R by default) instead of by
  character code; `sort(method = "radix")` is byte order.
* Treating `starts_with("")` as always TRUE.

## How to run
[`trie.R`](trie.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript datastructures/trie/trie.R
```

## Related lessons
* [Hash table](../hashtable/README.md) (each node's `children` is one).
* [String](../string/README.md): `longest_common_prefix`, which a trie also answers.
* An integration test checks `autocomplete` against filtering a sorted word list.
