# Rabin-Karp

Compare *hashes* of text windows with the hash of the pattern, updating the window hash in O(1)
as it slides. Only windows whose hash matches are compared character by character.

File: [`rabin-karp.js`](rabin-karp.js) ·
API: `rabinKarpHash(s)` → number, `rabinKarpSearch(text, pattern)` → start indices

## How it works
1. Hash = the string read as a number in base 256, modulo the prime `p = 1_000_000_007`:
   `h = (h * 256 + code(ch)) mod p` for each character (Horner's rule). `""` hashes to 0.
2. Hash the pattern and the first window `text[0..m)`.
3. Slide: `h = ((h - code(out) * 256^(m-1)) mod p * 256 + code(in)) mod p`.
   `256^(m-1) mod p` is computed once. Normalise the subtraction into `[0, p)`: JavaScript's `%`
   returns a negative remainder for a negative dividend.
4. When the window hash equals the pattern hash, **verify** the window character by character;
   only then report it. Two different strings can share a hash (a collision).

The numbers stay exact in plain JavaScript numbers: the largest intermediate value is about
`p * 256 ≈ 2.6·10^11`, far below 2^53.

## Complexity
| case | time | space |
|---|---|---|
| expected (few collisions) | O(n + m) | O(1) |
| worst (every window collides or matches) | O(n·m) | O(1) |

## When to use it
- Searching for **many patterns of the same length** at once: put their hashes in a set.
- Plagiarism / duplicate detection (fingerprints of all k-grams), substring equality checks in
  O(1) after O(n) preprocessing.
- For a single pattern with a guaranteed bound, prefer KMP or Z.

## Usage
```js
import { rabinKarpHash, rabinKarpSearch } from './rabin-karp.js';

rabinKarpHash('ab');                          // 24930 (97 * 256 + 98)
rabinKarpSearch('ABABDABACDABABCABAB', 'ABABCABAB');   // [10]
rabinKarpSearch('aaaa', 'aa');                // [0, 1, 2]
```

## Common mistakes
- Reporting hash hits without verifying them: collisions become false matches.
- A negative value after the subtraction (`%` in JS, Java, Go, Rust keeps the sign).
- Overflow: in languages with fixed-width integers, `h * 256` must not wrap; with JS numbers the
  products must stay below 2^53 (which is why the modulus is ~10^9, not ~10^18).
- Recomputing the window hash from scratch: O(n·m) every time.

## How to run
`rabin-karp.js` ends with a small `main()` demo that prints each step. It runs only when the
file is executed directly; importing it (as the tests and `index.js` do) prints nothing.

```bash
cd dsa/nodejs
node algorithms/stringmatching/rabinkarp/rabin-karp.js
```

## Related lessons
[naive](../naive/README.md), [kmp](../kmp/README.md),
[maxsumsubarray](../../slidingwindow/maxsumsubarray/README.md) (the same sliding update),
[hashtable](../../../datastructures/hashtable/README.md).
