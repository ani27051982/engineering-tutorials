# Longest increasing subsequence (Go)

Package `tutorials/dsa/algorithms/dynamicprogramming/longestincreasingsubsequence`, file `lis.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/dynamicprogramming/longestincreasingsubsequence/demo
```

## What it is

The longest subsequence (order kept, elements may be skipped) whose values
are **strictly** increasing. For `[10, 9, 2, 5, 3, 7, 101, 18]` the length
is 4, for example `[2, 5, 7, 101]`.

## How it works

**Length, O(n log n), patience sorting (`LISLength`).**

1. Keep `tails`, where `tails[k]` is the smallest value that can end an
   increasing subsequence of length `k + 1`. It is always sorted.
2. For each `x`, binary-search the first `tails[k] >= x` (lower bound).
3. If there is none, append `x` (a longer subsequence exists); otherwise
   overwrite `tails[k] = x` (same length, smaller tail, more room to grow).
4. The answer is `len(tails)`.

**One subsequence, O(n^2) DP (`LISSequence`).**

1. Right to left: `best[i] = 1 + max(best[j])` over `j > i` with
   `nums[j] > nums[i]` (1 if none): the longest run *starting* at `i`.
2. `need = max(best)`. Left to right, take `nums[i]` when `best[i] == need`
   and it is larger than the last value taken; then `need--`.

Taking the earliest usable index at every step returns the LIS whose index
list is lexicographically smallest, so every language returns the same one.

## Complexity

| Function | Time | Space |
|---|---|---|
| `LISLength` | O(n log n) | O(n) |
| `LISSequence` | O(n^2) | O(n) |

## When to use it

Longest chain of growing values (stock prices, version numbers), box/envelope
nesting after sorting by one dimension, the "minimum deletions to make a
sequence strictly increasing" (`n - LIS`). For very long inputs where you only
need the length, use the O(n log n) method.

## API

```go
func LISLength(nums []int) int
func LISSequence(nums []int) []int // canonical (lexicographically smallest indices)
```

## Usage

```go
longestincreasingsubsequence.LISLength([]int{10, 9, 2, 5, 3, 7, 101, 18})   // 4
longestincreasingsubsequence.LISSequence([]int{10, 9, 2, 5, 3, 7, 101, 18}) // [2 5 7 101]
```

## Common mistakes

* **Non-strict comparison** (`<=`): `[7, 7, 7, 7]` must give 1, not 4.
* **Upper bound (`bisect_right`) in patience sorting**: equal values then
  extend the pile and the same case returns 4.
* **Reading the answer from `tails`**: `tails` has the right length but is
  generally not a subsequence; reconstructing from the piles returns
  `[2, 3, 7, 18]`, a valid but different LIS.

## Related lessons

* [Longest common subsequence](../longestcommonsubsequence/README.md): LIS of
  `a` equals LCS of `a` and `sorted distinct(a)`.
* [Binary search](../../searching/binarysearch/README.md): the lower bound used
  by patience sorting.
