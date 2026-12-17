# Huffman coding (Rust)

`huffman_codes` and `huffman_total_bits` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `greedy_huffmancoding`.

```bash
cd dsa/rust
cargo run --example greedy_huffmancoding    # or: make run EXAMPLE=greedy_huffmancoding
```

## What it is

A binary code where frequent symbols get short codewords and rare ones long codewords, and no
codeword is a prefix of another (so a bit stream decodes without separators). Among all such
prefix-free codes, Huffman's minimises the total length Σ frequency × code length.

## How it works

1. Make one leaf per symbol and put them in a min-heap.
2. Repeat until one node is left: pop the two smallest, `x` then `y`, and push a new node with
   frequency `x + y`, **left child `x` (bit 0)** and **right child `y` (bit 1)**.
3. A symbol's code is the path from the root to its leaf. A lone symbol gets `"0"`.

**Canonical tie-break.** Equal frequencies are common, and different heaps break ties
differently, so the contract orders the heap by `(frequency, creation number)`: leaves are numbered
`0..n` in input order, merged nodes `n, n+1, …` as they are created. That makes the tree, and so
every code, identical in all six languages.

**Why greedy is optimal.** The two rarest symbols can be siblings at the deepest level of some
optimal tree; merging them gives a smaller instance of the same problem.

The tree lives in an arena (`Vec<Node>` with child indices) and is walked with an explicit stack,
so a very skewed tree cannot overflow the call stack.

## Complexity

| | |
|---|---|
| Time | O(n log n) (n heap pushes and pops) |
| Space | O(n) for the tree (plus the codes) |

## When to use it

The entropy-coding stage of DEFLATE (zip, gzip, PNG), JPEG and MP3. Not when the frequencies are
unknown or change over time (adaptive Huffman, arithmetic coding or ANS do better), nor for tiny
alphabets with skewed probabilities (a whole bit per symbol is the minimum).

## Usage

```rust
use dsa::algorithms::greedy::huffmancoding::{huffman_codes, huffman_total_bits};

let freqs = [("a", 45), ("b", 13), ("c", 12), ("d", 16), ("e", 9), ("f", 5)];
let codes = huffman_codes(&freqs)?;
assert_eq!(codes[0], ("a".to_string(), "0".to_string()));
assert_eq!(huffman_total_bits(&freqs)?, 224);
```

## Common mistakes

* Ordering the heap by frequency only: ties then depend on the heap implementation
  (`leaf ties with merged node` case expects `c = "0", a = "10", b = "11"`).
* Swapping left and right (0 and 1).
* A single symbol getting the empty code `""`.
* Accepting zero frequencies or duplicate symbols; both are errors (`HuffmanError`).

## Related lessons

[heap](../../../datastructures/heap/README.md) (the priority queue),
[binarytree](../../../datastructures/binarytree/README.md), [fractionalknapsack](../fractionalknapsack/README.md).
