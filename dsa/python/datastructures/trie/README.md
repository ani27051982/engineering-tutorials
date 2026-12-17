# Trie (`Trie`)

## What it is
A **prefix tree**: strings are stored character by character along shared paths.
Every node stands for one prefix (the root is the empty prefix), and a flag marks
the nodes where a stored word ends. "car", "cart" and "care" share the nodes c-a-r.
Every prefix question then costs O(length of the prefix), however many words are
stored: the structure behind autocomplete, spell checkers and IP routing tables.

## How it works
```
words: an, ant, be                  root
                                   /    \
                                  a      b
                                  |      |
                                  n*     e*
                                  |
                                  t*          * = end of a word
```

1. **insert(word)**: walk from the root, creating a child per missing character; mark
   the last node as a word end. Each node also counts the stored words below it, so
   `count_prefix` needs no subtree walk.
2. **search(word)**: walk the path; true only if it exists AND ends on a word mark.
3. **starts_with(prefix)** / **count_prefix(prefix)**: walk the path and read the
   counter. `starts_with` means "some stored word starts with it", so on an empty trie
   even `""` is false.
4. **autocomplete(prefix)**: walk to the prefix node, then a preorder walk visiting
   children in sorted character order yields the words already sorted by character
   code (`"Band" < "b" < "ban"`, since `"B" < "b"`).
5. **delete(word)**: decrement the counters along the path; the first node whose
   counter drops to 0 lies on no other word's path, so that whole branch is cut off
   (**pruning**). If no node drops to 0, only the word mark is cleared (deleting "an"
   keeps "ant"). The root is never removed.

Children are a `dict` keyed by character, so any character works (uppercase,
punctuation, spaces); an array of 26 handles only `a`-`z`. The empty string is a valid
word stored at the root. `node_count()` is always `1 + number of distinct non-empty
prefixes of the stored words`.

## Complexity (L = length of the word or prefix)
| Operation | Time |
|---|---|
| `insert`, `search`, `starts_with`, `count_prefix`, `delete` | O(L) |
| `autocomplete` | O(L + size of the subtree), plus sorting each node's children |
| `size`, `node_count` | O(1) |
| space | O(total characters stored), less with shared prefixes |

## API
| Method | Returns |
|---|---|
| `insert(word)` | `True` if new, `False` if already stored |
| `search(word)` | `bool`: the word itself is stored |
| `starts_with(prefix)` | `bool`: some stored word starts with `prefix` |
| `count_prefix(prefix)` | number of stored words with that prefix (`""` gives `size()`) |
| `autocomplete(prefix)` | stored words with that prefix, sorted by character code |
| `delete(word)` | `True` if it was stored (and prunes dead branches) |
| `size()`, `node_count()` | words; nodes including the root |

No method raises.

## When to use it
* Prefix search and autocomplete, word games (Boggle), dictionaries with prefix counts,
  longest-prefix match (routing), as a building block for Aho-Corasick.
* Not for plain membership tests: a hash set is simpler and usually faster, and a trie
  of long, unrelated keys wastes memory on single-child chains (see radix trees).

## Usage
```python
from datastructures.trie import Trie

trie = Trie()
for word in ["car", "cart", "care", "dog"]:
    trie.insert(word)
assert trie.autocomplete("car") == ["car", "care", "cart"]
assert trie.count_prefix("ca") == 3 and not trie.search("ca")
assert trie.delete("cart") and trie.autocomplete("car") == ["car", "care"]
assert trie.node_count() == 1 + 4 + 3   # root, c-a-r-e, d-o-g
```

## Common mistakes
* Deleting without pruning: `starts_with("appl")` still answers true after "apply" is gone.
* Pruning too much: deleting "an" must keep the nodes "ant" needs.
* A 26-slot child array (breaks on uppercase or any other character).
* Treating the empty string specially or forgetting it is a valid word.
* `starts_with("")` answering true on an empty trie.

## How to run
Run the demo in `main()` at the end of `trie.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m datastructures.trie.trie
```

## Related lessons
[hashtable](../hashtable/README.md), [string](../string/README.md),
[binarytree](../binarytree/README.md) (tree walks).
