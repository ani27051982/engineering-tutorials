# Huffman coding

## What it is
An optimal **prefix-free** binary code: frequent symbols get short codes, rare symbols
long ones, and no code is a prefix of another, so a bit stream decodes unambiguously.
It minimises the encoded length `Σ freq × len(code)`.

```python
huffman_codes(freqs: Sequence[tuple[str, int]]) -> list[tuple[str, str]]  # input order
huffman_total_bits(freqs: Sequence[tuple[str, int]]) -> int
```

Raises `ValueError` for an empty list, a frequency `<= 0` or a duplicate symbol.

## How it works
1. Make a leaf per symbol and put them in a min-heap.
2. While more than one tree remains: pop the two least frequent, `x` then `y`; make a
   parent with frequency `x + y`, **left = x (bit 0), right = y (bit 1)**; push it.
3. A symbol's code is the path from the root: left `0`, right `1`.

**Why greedy works.** In some optimal tree the two rarest symbols are siblings at the
deepest level (swap them there; costs can only drop). Merging them into one "super
symbol" leaves a smaller problem of the same kind.

**Canonical tie-break.** Many trees are optimal. To make the codes unique (and the same
in every language) each node gets a creation number, leaves `0..n-1` in input order and
internal nodes `n, n+1, ...` as they are created, and the heap orders by
`(frequency, creation number)`. A single symbol gets `"0"`.

CLRS example `a:45 b:13 c:12 d:16 e:9 f:5` gives
`a=0, c=100, b=101, f=1100, e=1101, d=111`, 224 bits.

## Complexity
O(n log n) time (n - 1 merges, each O(log n)), O(n) space for the tree.

## When to use it
* Inside DEFLATE (zip, gzip, PNG), JPEG and MP3 as the entropy-coding stage.
* When symbol frequencies are known and skewed.
* Not when frequencies are near uniform (fixed-length codes are as good) or when
  fractional bits matter (arithmetic coding / ANS beat it).

## Usage
```python
from algorithms.greedy.huffmancoding import huffman_codes, huffman_total_bits

freqs = [("a", 1), ("b", 1), ("c", 2)]
assert huffman_codes(freqs) == [("a", "10"), ("b", "11"), ("c", "0")]
assert huffman_total_bits(freqs) == 6
```

## Common mistakes
* Ordering the heap by frequency only: ties are then broken by whatever the heap library
  does, so different languages produce different (still optimal) codes.
* Swapping left/right: still optimal, but not the contract's codes.
* Giving a lone symbol the empty code `""`, which cannot be transmitted.
* Recursing on a very skewed tree (n levels deep); the walk here uses an explicit stack.

## How to run
Run the demo in `main()` at the end of `huffman_coding.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.greedy.huffmancoding.huffman_coding
```

## Related lessons
Heap / priority queue in `datastructures/heap`, [fractional knapsack](../fractionalknapsack/README.md)
(another exchange-argument greedy).
