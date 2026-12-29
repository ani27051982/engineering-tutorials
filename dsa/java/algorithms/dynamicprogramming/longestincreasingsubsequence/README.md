# Longest increasing subsequence (`LongestIncreasingSubsequence`)

The longest subsequence (order kept, elements may be skipped) whose values are **strictly**
increasing. `lisLength` returns its length in O(n log n); `lisSequence` returns one canonical
longest subsequence: the one whose list of indices is lexicographically smallest.

## How it works
**Length, by patience sorting** (`lisLength`):
1. Keep `tails`, where `tails[len]` is the smallest last value of any increasing subsequence of
   length `len + 1` seen so far. `tails` is always strictly increasing.
2. For each value `x`, binary-search the first tail `>= x` (lower bound).
3. If there is none, `x` extends the longest subsequence: append it. Otherwise overwrite that
   tail with `x`: a smaller tail can only make later extensions easier.
4. The answer is the size of `tails`. (`tails` itself is usually *not* a valid subsequence.)

**Canonical sequence** (`lisSequence`, O(n²)):
1. Right to left, `best[i]` = length of the longest increasing subsequence starting at `i`
   = `1 + max(best[j])` over `j > i` with `nums[j] > nums[i]`.
2. `need = max(best)`. Left to right, take `nums[i]` when `best[i] == need` and it is larger than
   the last value taken; then `need--`. Taking the earliest index that can still finish a
   full-length run gives the lexicographically smallest index list.

The textbook O(n²) DP for the length is the mirror image of step 1: `len[i] = 1 + max(len[j])`
over `j < i` with `nums[j] < nums[i]`.

## Complexity
| Function | Time | Space |
|---|---|---|
| `lisLength` (patience sorting) | O(n log n) | O(n) |
| `lisSequence` (DP + greedy walk) | O(n²) | O(n) |

## When to use it
- Longest chain of anything that must strictly grow: box nesting (after sorting one
  dimension), versions, scheduling by two keys, "minimum deletions to make a list
  strictly increasing" (`n - lis`).
- Use the patience method when you only need the length of a large input; use the DP when you
  need a specific subsequence or `n` is small.
- Not for *contiguous* runs (that is a single linear scan) and not for non-decreasing
  subsequences without changing the comparison.

## Usage
```java
import algorithms.dynamicprogramming.longestincreasingsubsequence.LongestIncreasingSubsequence;

int[] nums = {10, 9, 2, 5, 3, 7, 101, 18};
LongestIncreasingSubsequence.lisLength(nums);   // 4
LongestIncreasingSubsequence.lisSequence(nums); // [2, 5, 7, 101]
LongestIncreasingSubsequence.lisLength(new int[] {7, 7, 7, 7}); // 1 (strictly increasing)
```
There are no error cases; an empty array gives `0` and `[]`.

## Common mistakes
- Non-strict comparison (`<=`), so `[7, 7, 7, 7]` reports 4.
- Using an upper bound (first tail `> x`) in patience sorting, the same bug in disguise.
- Treating `tails` as the answer sequence, or rebuilding from the patience piles and expecting
  the canonical `[2, 5, 7, 101]` (you get `[2, 3, 7, 18]`, also longest but different).

## How to run
`LongestIncreasingSubsequence` has a `main` that demonstrates this lesson and prints each step.
From the repository root:
```bash
cd dsa/java
make run CLASS=algorithms.dynamicprogramming.longestincreasingsubsequence.LongestIncreasingSubsequence
# or, without make:
mvn -q compile && java -cp target/classes algorithms.dynamicprogramming.longestincreasingsubsequence.LongestIncreasingSubsequence
```

## Related lessons
- [longestcommonsubsequence](../longestcommonsubsequence/README.md): LIS of `a` equals the LCS
  of `a` and its sorted distinct values.
- [binarysearch](../../searching/binarysearch/README.md): the lower bound used on `tails`.
