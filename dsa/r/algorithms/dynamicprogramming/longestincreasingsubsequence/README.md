# Longest increasing subsequence (R)

File: [`longest_increasing_subsequence.R`](longest_increasing_subsequence.R) · functions `lis_length(nums)`, `lis_sequence(nums)`

## What it is
The longest subsequence (not necessarily contiguous) whose values are
**strictly** increasing. `c(10, 9, 2, 5, 3, 7, 101, 18)` has length 4.
`lis_length()` returns the length; `lis_sequence()` returns the *canonical*
subsequence: among all longest ones, the one whose list of positions is
lexicographically smallest (here `2 5 7 101`).

## How it works
**Length, O(n log n) patience sorting.** Keep `tails`, where `tails[k]` is the
smallest value that can end an increasing subsequence of length `k`
(`tails` itself is strictly increasing).
1. For each value `x`, binary-search the first `tails[k] >= x` (lower bound).
2. Replace `tails[k]` with `x`, or append `x` when every tail is smaller
   (the LIS just got longer).
3. The answer is `length(tails)`. Using the lower bound means an equal value
   replaces a tail instead of extending it, which makes the result strict.

**Sequence, O(n²) DP.**
1. `best[i]` = length of the longest strictly increasing subsequence that
   *starts* at `i`, filled right to left:
   `best[i] = 1 + max(best[j])` over `j > i` with `nums[j] > nums[i]`.
2. `need = max(best)`. Scan left to right and take `nums[i]` when
   `best[i] == need` and it is larger than the last value taken; `need`
   drops by one each time. Taking the earliest possible position gives the
   canonical answer.

`tails` is *not* an LIS itself, and rebuilding one from the patience piles
gives a different (valid but not canonical) answer, which is why the two
functions use different methods.

## Complexity
| | Time | Space |
|---|---|---|
| `lis_length` | O(n log n) | O(n) |
| `lis_sequence` | O(n²) | O(n) |
| textbook DP for the length | O(n²) | O(n) |

## When to use it
Ranking/ordering problems: longest chain of nested boxes or envelopes (after
sorting by one dimension), minimum deletions to make a sequence
strictly increasing (`n - LIS`), longest run of improving measurements.

## When not to
For a *contiguous* increasing run a single linear scan is enough; for
counting all increasing subsequences you need a different DP (or a Fenwick
tree). For the length alone on huge inputs, skip `lis_sequence` (O(n²)).

## API
* `lis_length(nums)`: the length as a double; `0` for empty input.
* `lis_sequence(nums)`: the canonical LIS as a numeric vector; `numeric(0)`
  for empty input.

Both accept a numeric vector or a list of numbers and reject NA or
non-numbers with `tutorial_value_error`.

## Usage
```r
source("load_all.R")
lis_length(c(10, 9, 2, 5, 3, 7, 101, 18))    # 4
lis_sequence(c(10, 9, 2, 5, 3, 7, 101, 18))  # 2 5 7 101
lis_length(c(7, 7, 7, 7))                    # 1 (strict)
```

## Common mistakes
* Non-strict comparison, or an upper bound (`bisect_right`) in patience
  sorting: `c(7, 7, 7, 7)` would give 4 instead of 1.
* Returning `tails` as "the LIS", or rebuilding it from the patience piles:
  that gives `2 3 7 18` for the classic example, not the canonical `2 5 7 101`.
* Forgetting the empty input (`max()` of an empty vector is `-Inf` in R).

## How to run
[`longest_increasing_subsequence.R`](longest_increasing_subsequence.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/dynamicprogramming/longestincreasingsubsequence/longest_increasing_subsequence.R
```

## Related lessons
* [longestcommonsubsequence](../longestcommonsubsequence/README.md): LIS of
  `x` equals the LCS of `x` and `sort(unique(x))`.
* [binarysearch](../../searching/binarysearch/README.md): the lower bound used here.
* [editdistance](../editdistance/README.md), another sequence DP.
