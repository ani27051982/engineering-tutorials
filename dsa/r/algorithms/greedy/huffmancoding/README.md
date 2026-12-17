# Huffman coding (R)

File: [`huffman_coding.R`](huffman_coding.R) · functions `huffman_codes(freqs)`, `huffman_total_bits(freqs)`

## What it is
An optimal **prefix code**: frequent symbols get short bit strings, rare ones
long strings, and no code is a prefix of another, so the bits decode
unambiguously. It minimises `Σ frequency × code length`.

## How it works
1. Every symbol is a leaf. Give each node a **creation number**: leaves
   0..n-1 in input order, internal nodes n, n+1, ... as they are made.
2. Put the leaves in a min-heap ordered by `(frequency, creation number)`.
3. While more than one node is left: pop `x`, pop `y`, create a node of
   frequency `freq(x) + freq(y)` with **left = x (bit 0)** and **right = y
   (bit 1)**, push it.
4. A symbol's code is the path from the root (walked with an explicit stack).
   A single symbol gets `"0"`.

The creation number is the tie-break that makes the tree unique: a heap
ordered by frequency alone breaks ties however its library likes, and
different languages would print different (equally optimal) codes.

## Complexity
| | Time | Space |
|---|---|---|
| `huffman_codes` | O(n log n) | O(n) |
| `huffman_total_bits` | O(n log n) | O(n) |

## When to use it
Lossless compression (DEFLATE/zip, JPEG and MP3 use Huffman stages),
building optimal merge orders (merging sorted files two at a time), any
"repeatedly combine the two smallest" problem.

## When not to
When symbol probabilities are not powers of 1/2 and every fraction of a bit
matters, arithmetic coding or ANS compress better. For adaptive streams use
adaptive Huffman or a context model.

## API
* `huffman_codes(freqs)`: a named character vector; names are the symbols in
  input order, values their codes.
* `huffman_total_bits(freqs)`: `Σ freq × nchar(code)`.

`freqs` is a list of `list(symbol, frequency)` pairs or a named numeric
vector. `tutorial_value_error` for no symbols, a frequency `<= 0`, or a
duplicate symbol.

## Usage
```r
source("load_all.R")
huffman_codes(c(a = 45, b = 13, c = 12, d = 16, e = 9, f = 5))
#      a      b      c      d      e      f
#    "0"  "101"  "100"  "111" "1101" "1100"
huffman_total_bits(c(a = 45, b = 13, c = 12, d = 16, e = 9, f = 5))  # 224
```

## Common mistakes
* A heap ordered by frequency only: ties (a leaf versus a merged node of the
  same weight) depend on the heap implementation.
* Swapping left and right (first popped must be bit 0).
* Giving a single symbol the empty code `""`.
* Recursing down a very skewed tree in R (deep recursion); walk it with a stack.

## How to run
[`huffman_coding.R`](huffman_coding.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/greedy/huffmancoding/huffman_coding.R
```

## Related lessons
* [graphutil heap](../../graphutil/README.md) and the heap data structure: the priority queue used here.
* [fractionalknapsack](../fractionalknapsack/README.md), [activityselection](../activityselection/README.md): other greedy proofs by exchange.
