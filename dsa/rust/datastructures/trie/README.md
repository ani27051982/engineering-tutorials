# Trie (prefix tree) (Rust)

`Trie` in [`mod.rs`](mod.rs): a set of strings that answers prefix questions in time proportional
to the prefix, not to the number of words stored.

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `trie`.

```bash
cd dsa/rust
cargo run --example trie    # or: make run EXAMPLE=trie
```

## What it is

A tree where each edge is labelled with one character and each node stands for the string spelled
by the path from the root. A node is **marked** when that string is a stored word. Words sharing a
prefix share its nodes:

```text
  (root)
    └─ c ─ a ─ r*
               ├─ d*
               └─ e*        * = end of a stored word ("car", "card", "care")
```

## How it works

1. **insert(word)**: walk from the root one character at a time, creating missing children; mark
   the last node. Every node on the path also counts one more word below it (`words_below`).
   Returns `false` if the word was already there (nothing changes then).
2. **search(word)**: walk the word; true only if the walk succeeds **and** the last node is marked.
3. **starts_with(prefix)**: walk the prefix; true if the walk succeeds.
4. **count_prefix(prefix)**: walk the prefix and read its `words_below` counter: O(L), no subtree walk.
5. **autocomplete(prefix)**: walk the prefix, then depth-first over its subtree, collecting every
   marked node. Children are kept in a `BTreeMap<char, Node>`, which iterates in character order,
   so the result is **sorted for free** (by character code: `"Band" < "b" < "ban"`).
6. **delete(word)**: unmark the word's node, decrement the counters on the path, then **prune**
   bottom-up every node that no longer leads to a word (`words_below == 0`). A word that is a
   prefix of another ("an" under "ant") only loses its mark.

The empty string is a valid word: it marks the root. Any `char` works (upper case, digits,
non-ASCII), since the map is keyed by `char` rather than an array of 26.

## Complexity

L = length of the word or prefix, σ = alphabet size (the child map costs O(log σ) per step).

| Operation | Time |
|---|---|
| `insert`, `search`, `starts_with`, `count_prefix`, `delete` | O(L log σ) |
| `autocomplete(prefix)` | O(L log σ + size of the prefix's subtree) |
| `len`, `is_empty` | O(1) |
| `node_count` | O(nodes) |
| space | O(total characters stored), less when prefixes are shared |

## When to use it

Autocomplete and type-ahead, spell checking, word games (Boggle, crosswords), IP routing (longest
prefix match on bits), and as the core of Aho–Corasick multi-pattern search. When you only need
exact membership, a [hash table](../hashtable/README.md) uses less memory; when you need sorted
order and ranges but not prefix counts, a `BTreeSet<String>` with `range(prefix..)` also works.

## API

| Fixture name | Rust | Returns |
|---|---|---|
| `insert(w)` / `delete(w)` | same, `&str` | `bool`: whether the set changed |
| `search(w)`, `starts_with(p)` | same | `bool` |
| `count_prefix(p)` | same | `usize` |
| `autocomplete(p)` | same | sorted `Vec<String>` |
| `size()`, `is_empty()`, `node_count()` | `len()`, same, same | |

`Trie` also implements `FromIterator<&str>`.

## Usage

```rust
use dsa::datastructures::trie::Trie;

let mut words: Trie = ["car", "card", "care", "cat"].into_iter().collect();
assert_eq!(words.count_prefix("car"), 3);
assert_eq!(words.autocomplete("car"), vec!["car", "card", "care"]);
assert!(words.delete("card"));
assert!(!words.starts_with("card")); // branch pruned
assert!(words.search("car"));
```

## Common mistakes

* Deleting without pruning, so `starts_with` still finds prefixes of deleted words
  (`trie_delete_prunes_dead_branches`).
* Pruning too much when the deleted word is a prefix of another (`trie_delete_prefix_word_keeps_longer_words`).
* Rejecting or mishandling the empty string (`trie_empty_string_word`).
* Confusing `search` (whole word) with `starts_with` (any prefix).
* Assuming 26 lowercase letters: one capital letter or accent then indexes out of bounds.

## Related lessons

[Hash table](../hashtable/README.md), [string](../string/README.md),
[KMP](../../algorithms/stringmatching/kmp/README.md) and the other string-matching lessons,
[binary tree](../binarytree/README.md) (the same depth-first walk).
