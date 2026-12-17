# Huffman coding (Go)

Package `tutorials/dsa/algorithms/greedy/huffmancoding`, file `huffman.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/greedy/huffmancoding/demo
```

## What it is

A way to give each symbol a binary code word so that frequent symbols get
short codes, no code is a prefix of another (so a bit stream decodes
unambiguously), and the total encoded length `sum(freq * len(code))` is as
small as possible.

## How it works

1. Each symbol becomes a leaf with **creation number** 0..n-1 (input order).
2. Put all leaves in a min-heap ordered by `(frequency, creation number)`.
3. Pop `x`, then `y`; push a new node with frequency `x + y`, the next
   creation number (n, n+1, ...), **left = x (bit 0), right = y (bit 1)**.
4. Repeat until one node (the root) is left.
5. A symbol's code is the path from the root to its leaf. A lone symbol
   gets `"0"`.

The creation number makes the heap order total, so ties never depend on
the heap implementation and every language prints the same codes.

Why greedy works: in some optimal tree the two rarest symbols are siblings
at the deepest level; merging them reduces the problem to n-1 symbols.

## Complexity

| | Time | Space |
|---|---|---|
| `HuffmanCodes`, `HuffmanTotalBits` | O(n log n) | O(n) |

## When to use it

Lossless compression (DEFLATE/ZIP, JPEG and MP3 back ends), whenever symbol
frequencies are known and skewed. Not useful when all symbols are equally
likely (a fixed-length code is just as good), and arithmetic coding beats it
when probabilities are far from powers of 1/2.

## API

```go
type Frequency struct { Symbol string; Count int }
type Code struct { Symbol, Bits string }
func HuffmanCodes(freqs []Frequency) ([]Code, error) // input order
func HuffmanTotalBits(freqs []Frequency) (int, error)
// ErrNoSymbols, ErrNonPositiveFrequency, ErrDuplicateSymbol
```

## Usage

```go
codes, _ := huffmancoding.HuffmanCodes([]huffmancoding.Frequency{{"a", 1}, {"b", 1}, {"c", 2}})
// [{a 10} {b 11} {c 0}]
```

## Common mistakes

* **Heap ordered by frequency only**: ties then depend on the library
  (`{a:1, b:1, c:2}` must give `c="0", a="10", b="11"`).
* **Swapping left and right** (first popped must be bit 0).
* **Empty code for a single symbol.**
* **Recursing with a shared prefix buffer** and keeping a slice of it: copy
  the bytes (here `string(prefix)`) when a leaf is reached.

## Related lessons

* [Heap / priority queue](../../../datastructures/heap/README.md): the min-heap that drives the merge.
* [Fractional knapsack](../fractionalknapsack/README.md): another exchange-argument greedy.
