# Trie / prefix tree (`Trie`)

A **trie** stores a set of strings as a tree of characters. Each node stands for
a prefix: the root is `""`, and following the edge labelled `c` from the node
for `p` leads to the node for `p + c`. Nodes where a stored word ends are marked.
Words that share a prefix share its path, so every prefix question costs only
the length of the prefix, however many words are stored.

File: [`trie.js`](trie.js)

```
words: to, tea, ten, in, inn          (root)
                                      /     \
                                     t       i
                                    / \       \
                                  *o   e       *n
                                      / \        \
                                    *a  *n       *n      (* = end of a word)
```

## How it works
- **insert(word)**: walk from the root, creating missing child nodes, and mark the last node.
  Every node on the path also increments `wordCount` (words in its subtree).
- **search(word)**: walk; true only if the walk succeeds AND the last node is marked.
- **startsWith(prefix)** / **countPrefix(prefix)**: walk to the prefix node and read its
  `wordCount` (so `startsWith("")` is false on an empty trie: no stored word starts with it).
- **autocomplete(prefix)**: walk to the prefix node, then depth-first visit its subtree with
  children in ascending character order. A word is emitted before its extensions, so the
  output is already sorted by character code (`"Band" < "b" < "ban"`).
- **delete(word)**: unmark the last node, decrement the counters along the path, then
  **prune** bottom-up every node whose subtree no longer holds a word (the root stays).
- Children are a `Map` keyed by character: any ASCII character works, upper case included.
- The empty string is a valid word, stored at the root.

Invariant: `nodeCount() === 1 + number of distinct non-empty prefixes of the stored words`.

## Complexity (`L` = length of the word/prefix, `k` = nodes below the prefix)

| Operation | Time |
|---|---|
| `insert`, `search`, `startsWith`, `countPrefix`, `delete` | O(L) |
| `autocomplete` | O(L + k log k) (children sorted at each node) |
| `size`, `nodeCount` | O(1) |
| Space | O(total characters stored) in the worst case, less with shared prefixes |

## When to use it
- Autocomplete, spell checkers, IP routing (longest prefix match), word games (Boggle),
  counting words with a given prefix.
- Not when you only need exact lookups (a hash set is simpler) or memory is tight
  (one node per character adds up; compressed tries/radix trees fix that).

## API

| Method | Returns |
|---|---|
| `insert(word)` | `true` if new, `false` if already stored |
| `search(word)` | `true` if `word` itself is stored |
| `startsWith(prefix)` | `true` if some stored word starts with `prefix` |
| `countPrefix(prefix)` | number of stored words starting with `prefix` (`""` → `size()`) |
| `autocomplete(prefix)` | sorted list of stored words starting with `prefix` |
| `delete(word)` | `true` if it was stored (and prunes dead nodes) |
| `size()`, `nodeCount()` | words stored, nodes including the root |
| `Trie.from(words)` | new trie |

No method throws.

## Usage

```js
import { Trie } from './index.js';

const trie = Trie.from(['ban', 'banana', 'band', 'Band', 'apple']);
trie.autocomplete('ban');  // ['ban', 'banana', 'band']
trie.countPrefix('b');     // 3
trie.delete('banana');     // true, prunes the nodes for "bana", "banan", "banana"
trie.startsWith('bana');   // false
```

## Common mistakes
- **Delete without pruning**: the word is gone but its nodes stay, so `startsWith` lies.
- **Pruning too much**: deleting `"an"` must keep `"ant"` (the node is still on its path).
- An array of 26 children: breaks on upper case and punctuation.
- Treating "the path exists" as "the word exists": a prefix is not a word unless marked.
- Sorting autocomplete with `localeCompare`: that is locale order, not character-code order.

## How to run
`trie.js` ends with a small `main()` demo that prints each step. It runs only when the file
is executed directly; importing it (as the tests and `index.js` do) prints nothing.

```bash
cd dsa/nodejs
node datastructures/trie/trie.js
```

## Related lessons
- [`../hashtable`](../hashtable/README.md): exact lookup without prefix queries.
- [`../../algorithms/stringmatching`](../../algorithms/stringmatching/README.md): searching inside one long text.
- Integration test: `tests/integration/datastructures-trie-autocomplete-sortedfilter.test.js`.
- Regression bugs: `tests/regression/datastructures-trie-bugs.test.js`.
