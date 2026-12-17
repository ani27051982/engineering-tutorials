# Edit distance (Levenshtein)

The minimum number of single-character edits (insert, delete, substitute; each costs 1)
that turn one string into another. `"kitten"` → `"sitting"` takes 3.

File: [`edit-distance.js`](edit-distance.js) · API: `editDistance(a, b)` → number

## How it works
1. `dist[i][j]` is the distance between the first `i` characters of `a` and the first `j` of `b`.
2. Borders: `dist[i][0] = i` (delete all `i`), `dist[0][j] = j` (insert all `j`).
3. Inside, the last character is either deleted from `a` (`dist[i-1][j] + 1`), inserted from `b`
   (`dist[i][j-1] + 1`), or the two last characters are aligned (`dist[i-1][j-1]`, plus 1 if
   they differ). Take the minimum.
4. Each row only needs the row above it, so keep two rows instead of the full table.

## Complexity
| | time | space |
|---|---|---|
| two-row DP | O(\|a\| \|b\|) | O(\|b\|) |

(Swap the arguments to make the row the shorter string if memory matters.)

## When to use it
- Spell checking and "did you mean", fuzzy search, DNA/sequence comparison, diff tools.
- When adjacent swaps should cost 1, use the Damerau-Levenshtein variant instead.
- For "longest common subsequence" style similarity (only inserts and deletes), use LCS:
  distance = `|a| + |b| - 2 * lcs`.

## Usage
```js
import { editDistance } from './edit-distance.js';

editDistance('kitten', 'sitting');   // 3
editDistance('', 'abc');             // 3
editDistance('A', 'a');              // 1 (case-sensitive)
```

## Common mistakes
- Leaving the first row/column at 0: distances to the empty string come out 0.
- Charging 2 for a substitution (that is delete + insert, i.e. the LCS distance).
- Comparing case-insensitively by accident (`toLowerCase` somewhere upstream).
- Overwriting the single row in place without saving the diagonal value first.

## How to run
`edit-distance.js` ends with a small `main()` demo that prints each step. It runs only when
the file is executed directly; importing it (as the tests and `index.js` do) prints nothing.

```bash
cd dsa/nodejs
node algorithms/dynamicprogramming/editdistance/edit-distance.js
```

## Related lessons
[longestcommonsubsequence](../longestcommonsubsequence/README.md) (the same table shape),
[knapsack](../knapsack/README.md) (another rolling-row DP).
