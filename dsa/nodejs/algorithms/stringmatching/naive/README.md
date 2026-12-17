# Naive string matching

Find every position where a pattern occurs in a text by trying every alignment.

File: [`naive-search.js`](naive-search.js) · API: `naiveSearch(text, pattern)` → start indices

## How it works
1. For each alignment `i` from `0` to `n - m` (inclusive), compare `pattern[0..m)` with
   `text[i..i+m)` character by character.
2. Stop at the first mismatch; if all `m` characters match, record `i`.
3. Alignments are independent, so overlapping matches (`"aa"` in `"aaaa"` at 0, 1, 2) are all found.

All four search lessons share one contract: overlapping matches, ascending indices, `[]` when the
pattern is longer than the text, and an empty pattern is an error.

## Complexity
| | time | space |
|---|---|---|
| worst case | O(n·m) | O(1) |
| typical text | ≈ O(n) (mismatches come early) | O(1) |

## When to use it
- Short patterns and texts, or a one-off search: no preprocessing, very little code, and it is
  what `indexOf` does under the hood for small inputs.
- The baseline every faster matcher is tested against.
- Avoid for long, repetitive inputs (DNA, logs full of repeated prefixes): use KMP or Z.

## Usage
```js
import { naiveSearch } from './naive-search.js';

naiveSearch('ABABDABACDABABCABAB', 'ABABCABAB');   // [10]
naiveSearch('aaaa', 'aa');                         // [0, 1, 2]
naiveSearch('abc', '');                            // throws RangeError
```

## Common mistakes
- Loop bound `i < n - m`: misses a match that ends exactly at the end of the text.
- Jumping `i += m` after a match: loses overlapping matches.
- Allowing an empty pattern, which "matches" at every index.

## How to run
`naive-search.js` ends with a small `main()` demo that prints each step. It runs only when
the file is executed directly; importing it (as the tests and `index.js` do) prints nothing.

```bash
cd dsa/nodejs
node algorithms/stringmatching/naive/naive-search.js
```

## Related lessons
[kmp](../kmp/README.md), [rabinkarp](../rabinkarp/README.md), [zalgorithm](../zalgorithm/README.md).
