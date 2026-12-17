# Huffman coding (`HuffmanCoding`)

Builds an optimal **prefix-free** binary code: frequent symbols get short codes, and no code is
a prefix of another, so a bit stream decodes without separators. Among all prefix-free codes,
Huffman's minimises `Σ frequency · code length`.

## How it works
1. Make a leaf per symbol. Give every node a **creation number**: leaves `0..n-1` in input
   order, internal nodes `n, n+1, …` as they are created.
2. Put all leaves in a min-priority queue ordered by `(frequency, creation number)`.
3. While more than one node remains: pop `x`, pop `y`, push a new node with frequency
   `x + y`, **left = x** (bit `0`) and **right = y** (bit `1`).
4. A symbol's code is the path from the root: `0` for left, `1` for right.
5. A single symbol gets `"0"`.

The creation number makes every tie (equal frequencies, including a leaf against a merged node)
resolve the same way in every language, so the exact codes are reproducible. Other tie rules
give different codes with the same total length.

**Why greedy works:** some optimal tree has the two rarest symbols as sibling leaves at the
deepest level; merging them and treating the pair as one symbol leaves a smaller problem of the
same kind.

CLRS example, frequencies a:45 b:13 c:12 d:16 e:9 f:5 → a=0, c=100, b=101, f=1100, e=1101,
d=111, 224 bits in total (fixed 3-bit codes would need 300).

## Complexity
| Time | Space |
|---|---|
| O(n log n) (n heap operations) | O(n) |

## When to use it
- Inside compressors (DEFLATE/zip, JPEG, MP3) as the entropy-coding stage.
- Not optimal when symbol probabilities are far from powers of 1/2 or change over time:
  arithmetic coding / ANS do better; adaptive Huffman handles changing statistics.

## Usage
```java
import algorithms.greedy.huffmancoding.HuffmanCoding;
import algorithms.greedy.huffmancoding.HuffmanCoding.SymbolFrequency;

var freqs = List.of(new SymbolFrequency("a", 45), new SymbolFrequency("b", 13), new SymbolFrequency("c", 12),
        new SymbolFrequency("d", 16), new SymbolFrequency("e", 9), new SymbolFrequency("f", 5));
HuffmanCoding.huffmanCodes(freqs);     // [a=0, b=101, c=100, d=111, e=1101, f=1100] (input order)
HuffmanCoding.huffmanTotalBits(freqs); // 224
```
An empty list, a frequency `<= 0` or a repeated symbol throws `IllegalArgumentException`.

## Common mistakes
- Ordering the queue by frequency only: ties then depend on the library's heap, so the codes
  differ between languages (`leaf ties with merged node` expects c=0, a=10, b=11).
- Swapping left and right (the second popped node must get bit `1`).
- Giving a single symbol the empty code `""`.

## How to run
`HuffmanCoding` has a `main` that demonstrates this lesson and prints each step. From the
repository root:
```bash
cd dsa/java
make run CLASS=algorithms.greedy.huffmancoding.HuffmanCoding
# or, without make:
mvn -q compile && java -cp target/classes algorithms.greedy.huffmancoding.HuffmanCoding
```

## Related lessons
- [heap / priority queue](../../../datastructures/heap/README.md): the queue that drives the merges.
- [activityselection](../activityselection/README.md): another greedy proved by an exchange argument.
