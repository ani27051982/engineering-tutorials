# Longest increasing subsequence (LIS)

## What it is
The longest subsequence (elements in their original order, not necessarily
adjacent) whose values are **strictly** increasing. In `[10, 9, 2, 5, 3, 7, 101, 18]`
the longest has length 4, for example `2, 5, 7, 101`.

```python
lis_length(nums: Sequence[int]) -> int          # O(n log n), patience sorting
lis_sequence(nums: Sequence[int]) -> list[int]  # O(n^2), the canonical LIS
```

No errors: `[]` gives `0` and `[]`.

## How it works

### Length in O(n log n): patience sorting
1. Keep `tails`, where `tails[k]` is the smallest value that can end an increasing
   subsequence of length `k + 1` seen so far. It is always strictly increasing.
2. For each `x`, find `k = bisect_left(tails, x)`, the first tail `>= x`.
3. If `k == len(tails)`, `x` extends the longest subsequence: append it.
   Otherwise `x` is a better (smaller or equal) ending for length `k + 1`: replace `tails[k]`.
4. The answer is `len(tails)`.

Trace for `[10, 9, 2, 5, 3, 7, 101, 18]`:
`[10]` → `[9]` → `[2]` → `[2, 5]` → `[2, 3]` → `[2, 3, 7]` → `[2, 3, 7, 101]` → `[2, 3, 7, 18]`, length 4.

### The canonical sequence in O(n²)
Many subsequences can be longest. To make every language agree, `lis_sequence`
returns the one whose **list of indices** is lexicographically smallest:

1. `best[i]` = length of the longest increasing subsequence that *starts* at `i`,
   computed right to left: `best[i] = 1 + max(best[j] for j > i if nums[j] > nums[i])`.
2. `need = max(best)`. Scan left to right; take `nums[i]` when `best[i] == need` and it is
   larger than the last value taken, then `need -= 1`.

For the example this gives `[2, 5, 7, 101]` (indices 2, 3, 5, 6).

## Complexity
| Function | Time | Space |
|---|---|---|
| `lis_length` | O(n log n) | O(n) |
| `lis_sequence` | O(n²) | O(n) |
| (textbook DP, length only) | O(n²) | O(n) |

## When to use it
* Longest chain of anything with a total order: stacking boxes, nested envelopes
  (sort by one dimension, LIS on the other), scheduling with increasing keys.
* `n - lis_length(nums)` = fewest deletions to make a sequence strictly increasing.
* Patience sorting is the fast choice when you only need the length.
* Not for "longest increasing *substring*" (contiguous): that is a one-pass scan.

## Usage
```python
from algorithms.dynamicprogramming.longestincreasingsubsequence import lis_length, lis_sequence

assert lis_length([10, 9, 2, 5, 3, 7, 101, 18]) == 4
assert lis_sequence([10, 9, 2, 5, 3, 7, 101, 18]) == [2, 5, 7, 101]
assert lis_length([7, 7, 7, 7]) == 1   # strictly increasing
```

## Common mistakes
* `bisect_right` (upper bound) or `<=` comparisons: counts equal values, so `[7, 7, 7, 7]` gives 4.
* Returning `tails` as the subsequence: it mixes values from different moments
  (`[2, 3, 7, 18]` happens to be valid here, but in general it is not even a subsequence).
* Expecting patience-pile reconstruction to give the canonical answer: it returns `[2, 3, 7, 18]`.

## How to run
Run the demo in `main()` at the end of `longest_increasing_subsequence.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.dynamicprogramming.longestincreasingsubsequence.longest_increasing_subsequence
```

## Related lessons
[Longest common subsequence](../longestcommonsubsequence/README.md) (LIS of `a` = LCS of `a`
and `sorted(set(a))`), [binary search](../../searching/binarysearch/README.md) (`lower_bound`).
