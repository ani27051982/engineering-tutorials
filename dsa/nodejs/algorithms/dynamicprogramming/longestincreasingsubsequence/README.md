# Longest increasing subsequence (LIS)

Given an array, find the longest subsequence (not necessarily contiguous) whose values
are **strictly** increasing.

File: [`longest-increasing-subsequence.js`](longest-increasing-subsequence.js) ·
API: `lisLength(nums)` → length, `lisSequence(nums)` → the canonical subsequence

## How it works

**Length, patience sorting (O(n log n)).**
1. Keep `tails`, where `tails[k]` is the smallest possible last value of an increasing
   subsequence of length `k + 1`. It is always strictly increasing.
2. For each `x`, binary-search the first tail `>= x` (lower bound).
   If there is none, append `x` (a longer subsequence now exists); otherwise replace that
   tail with `x` (a subsequence of that length can now end lower, which only helps later).
3. The answer is `tails.length`. Note that `tails` itself is usually *not* a valid subsequence.

**The subsequence itself (O(n^2)).** Several subsequences can be longest; the lesson returns
the one whose *indices* are lexicographically smallest, so every language agrees:
1. Right to left, `best[i] = 1 + max(best[j])` for `j > i` with `nums[j] > nums[i]` (1 if none):
   the longest subsequence that *starts* at `i`.
2. Left to right, with `need = max(best)`: take the first `i` with `best[i] === need` whose value
   is bigger than the last one taken, then decrement `need`.

For `[10, 9, 2, 5, 3, 7, 101, 18]`: length 4, sequence `[2, 5, 7, 101]`.

## Complexity
| function | time | space |
|---|---|---|
| `lisLength` | O(n log n) | O(n) |
| `lisSequence` | O(n^2) | O(n) |

## When to use it
- Longest chain of growing values: stacking boxes, envelopes (sort by one side, LIS on the other),
  longest rising streak of scores with gaps allowed.
- Building block for "minimum deletions to make strictly increasing" (`n - LIS`).
- Not for *contiguous* runs: that is a single linear scan.

## Usage
```js
import { lisLength, lisSequence } from './longest-increasing-subsequence.js';

lisLength([10, 9, 2, 5, 3, 7, 101, 18]);    // 4
lisSequence([10, 9, 2, 5, 3, 7, 101, 18]);  // [2, 5, 7, 101]
lisLength([7, 7, 7, 7]);                    // 1 (strictly increasing)
```

## Common mistakes
- Upper bound (`bisect_right`) in patience sorting: equal values extend the run, so
  `[7, 7, 7, 7]` wrongly gives 4.
- `>=` instead of `>` in the O(n^2) DP: same bug, non-strict subsequences.
- Returning `tails` as "the" subsequence: it mixes values from different candidates.
- Rebuilding from patience piles and expecting the canonical answer: it returns `[2, 3, 7, 18]`
  for the example above, a valid LIS but not the lexicographically smallest by index.

## How to run
`longest-increasing-subsequence.js` ends with a small `main()` demo that prints each step.
It runs only when the file is executed directly; importing it (as the tests and `index.js`
do) prints nothing.

```bash
cd dsa/nodejs
node algorithms/dynamicprogramming/longestincreasingsubsequence/longest-increasing-subsequence.js
```

## Related lessons
[longestcommonsubsequence](../longestcommonsubsequence/README.md) (LIS of a permutation is an LCS
with its sorted copy), [binarysearch](../../searching/binarysearch/README.md) (lower bound).
