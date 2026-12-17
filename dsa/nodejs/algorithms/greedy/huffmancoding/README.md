# Huffman coding

An optimal **prefix-free** binary code: frequent symbols get short codes, rare symbols long
ones, and no code is a prefix of another, so a bit stream decodes without separators.

File: [`huffman-coding.js`](huffman-coding.js) ·
API: `huffmanCodes(freqs)` → `[[symbol, code], ...]` in input order,
`huffmanTotalBits(freqs)` → Σ frequency × code length

## How it works
1. Make a leaf per symbol and put them all in a min-heap.
2. Pop the two least frequent nodes `x` then `y`; push a new node with frequency
   `x + y`, left child `x` (bit `0`), right child `y` (bit `1`).
3. Repeat until one node (the root) remains. A symbol's code is the path from the root.

**Canonical tie-break.** Equal frequencies are common, and different heaps break ties
differently, giving different (equally optimal) codes. To make every language agree, each node
gets a *creation number* (leaves 0..n-1 in input order, internal nodes n, n+1, ... as they are
created) and the heap orders by `(frequency, creation number)`. A single symbol gets `"0"`.

Example (CLRS): `a:45 b:13 c:12 d:16 e:9 f:5` → `a=0, c=100, b=101, f=1100, e=1101, d=111`,
224 bits in total (a fixed 3-bit code would need 300).

## Complexity
| step | time | space |
|---|---|---|
| n - 1 merges with a binary heap | O(n log n) | O(n) |
| reading the codes | O(n · depth) | O(n) |

## When to use it
- Lossless compression back ends (DEFLATE/zip, JPEG, MP3 all use Huffman stages).
- When symbol frequencies are known and stable. For adaptive or near-entropy coding, arithmetic
  coding or ANS compress better.

## Usage
```js
import { huffmanCodes, huffmanTotalBits } from './huffman-coding.js';

huffmanCodes([['a', 45], ['b', 13], ['c', 12], ['d', 16], ['e', 9], ['f', 5]]);
// [['a','0'], ['b','101'], ['c','100'], ['d','111'], ['e','1101'], ['f','1100']]
huffmanTotalBits([['a', 45], ['b', 13], ['c', 12], ['d', 16], ['e', 9], ['f', 5]]);   // 224
huffmanCodes([['x', 7]]);                                                              // [['x', '0']]
```

## Common mistakes
- Ordering the heap by frequency only: ties are then broken by heap internals, and a merged
  node may come before a leaf of the same frequency in one language and after it in another.
- Swapping left and right (first popped must be bit `0`).
- A single symbol getting the empty code `""`, which cannot be written to a stream.
- Recursing to read codes: a skewed tree can be as deep as the number of symbols.

## How to run
`huffman-coding.js` ends with a small `main()` demo that prints each step. It runs only when
the file is executed directly; importing it (as the tests and `index.js` do) prints nothing.

```bash
cd dsa/nodejs
node algorithms/greedy/huffmancoding/huffman-coding.js
```

## Related lessons
[heap](../../../datastructures/heap/README.md) (the priority queue),
[activityselection](../activityselection/README.md), [trie](../../../datastructures/trie/README.md)
(a prefix tree, like the code tree).
