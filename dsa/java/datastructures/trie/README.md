# Trie (`Trie`)

A trie (prefix tree, from re*trie*val) stores strings character by character: each edge is one
character, and all words sharing a prefix share the path that spells it. Looking up a word of
length L costs O(L), independent of how many words are stored, and "all words starting with p"
is a walk to one node followed by its subtree.

```
words: an, ant, and, be            (*) = a stored word ends here; counts in brackets
            root [4]
           /        \
        a [3]       b [1]
          |           |
       n* [3]       e* [1]
        /   \
    d* [1]  t* [1]
```

## How it works
Each node has a `TreeMap<Character, Node>` of children (any ASCII character, uppercase too, so
not an array of 26), an `isWord` flag and `count`, the number of stored words in its subtree.
1. **insert(w)**: walk/create one node per character, increment every `count` on the path,
   mark the last node as a word. Returns `false` (and changes nothing) if `w` was already stored.
2. **search(w)**: walk; true iff the path exists and its last node is a word.
3. **startsWith(p)**: true iff the path exists. Because every non-root node lies on some stored
   word's path, reaching it is enough. An empty trie answers `false` even for `""`.
4. **countPrefix(p)**: the `count` of the node at the end of `p`: O(L).
5. **autocomplete(p)**: depth-first from that node, emitting a word before descending, children
   in `TreeMap` order, so the result is sorted by character code (`"Band" < "b" < "ban"`).
6. **delete(w)**: decrement counts along the path; the first child whose count reaches 0 is cut
   off with its whole (now dead) branch. Nodes still used by other words stay (deleting `"an"`
   keeps `"ant"`). The root is never removed. The empty string is a word stored at the root.

## Complexity (L = length of the word or prefix)
| Operation | Time |
|---|---|
| `insert`, `search`, `startsWith`, `countPrefix`, `delete` | O(L) (× log of the alphabet for the `TreeMap`) |
| `autocomplete` | O(L + size of the subtree) |
| `size`, `nodeCount` | O(1) |
| Space | O(total characters), less when prefixes are shared |

## When to use it
- Prefix queries: autocomplete, spell checking, IP routing (longest prefix match), word games
  (Boggle), dictionaries where prefixes matter.
- Not for plain exact lookup of whole strings: a `HashMap`/`HashSet` is simpler and usually
  faster. Tries can also use a lot of memory for sparse, long keys (compressed tries/radix trees
  fix that).

## API
| Method | Behaviour |
|---|---|
| `insert(w)` | `true` if new |
| `search(w)`, `startsWith(p)` | booleans |
| `countPrefix(p)` | stored words with prefix `p` (`""` → size) |
| `autocomplete(p)` | sorted list of stored words with prefix `p` (including `p` itself) |
| `delete(w)` | `true` if it was stored; prunes dead branches |
| `size()`, `nodeCount()` | `nodeCount = 1 + distinct non-empty prefixes of stored words` |

## Usage
```java
Trie t = new Trie();
for (String w : List.of("car", "cart", "cat", "dog")) t.insert(w);
t.autocomplete("ca");   // [car, cart, cat]
t.countPrefix("car");   // 2
t.delete("cart");
t.startsWith("cart");   // false: the branch was pruned
```

## Common mistakes
- Children as `new Node[26]` indexed by `c - 'a'`: crashes on uppercase or punctuation.
- `delete` that only clears the word flag: dead branches make `startsWith` lie.
- Pruning too much: removing nodes still used by longer words.
- Confusing `search` (whole word) with `startsWith` (any prefix).
- Forgetting the empty string is a legal word (stored at the root).

## How to run
`Trie` has a `main` that demonstrates this lesson and prints each step. From the repository root:
```bash
cd dsa/java
make run CLASS=datastructures.trie.Trie
# or, without make:
mvn -q compile && java -cp target/classes datastructures.trie.Trie
```

## Related lessons
[hashtable](../hashtable/README.md) (exact-match alternative),
[string](../string/README.md), [binarysearch](../../algorithms/searching/binarysearch/README.md)
(prefix search on a sorted list, compared in the integration tests).
