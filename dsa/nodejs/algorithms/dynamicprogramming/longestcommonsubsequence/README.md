# Longest common subsequence (LCS)

The length of the longest sequence of characters that appears in both strings in
the same order, not necessarily contiguously ("ace" is a subsequence of "abcde").

File: [`longest-common-subsequence.js`](longest-common-subsequence.js) · API: `lcs(a, b)` → length

## How it works
1. `table[i][j]` = LCS length of the first `i` chars of `a` and the first `j` chars of `b`; row 0 and column 0 are 0.
2. If `a[i-1] === b[j-1]`: `table[i][j] = table[i-1][j-1] + 1` (extend the diagonal).
3. Otherwise: `table[i][j] = max(table[i-1][j], table[i][j-1])` (drop a character from one string).
4. The answer is `table[|a|][|b|]`.

## Complexity
Time O(|a| * |b|), space O(|a| * |b|) (two rows would suffice; the full table is easier to read and lets you reconstruct the subsequence).

## When to use it
- Diff tools, DNA/protein comparison, version-control merges, plagiarism detection.
- The same table shape underlies [edit distance](../editdistance/README.md).

## Usage
```js
import { lcs } from './longest-common-subsequence.js';

lcs('AGGTAB', 'GXTXAYB');   // 4 ("GTAB")
lcs('abc', 'def');          // 0
```

## Common mistakes
- Confusing subsequence with substring (longest common substring resets to 0 on a mismatch).
- Off-by-one: the table has `|a| + 1` rows and `|b| + 1` columns.
- Comparing by UTF-16 code unit: characters outside the BMP (emoji) count as two units.

## How to run
`longest-common-subsequence.js` ends with a small `main()` demo that prints each step. It
runs only when the file is executed directly; importing it (as the tests and `index.js` do)
prints nothing.

```bash
cd dsa/nodejs
node algorithms/dynamicprogramming/longestcommonsubsequence/longest-common-subsequence.js
```
