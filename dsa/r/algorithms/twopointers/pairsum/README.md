# Pair sum (R)

File: [`pair_sum.R`](pair_sum.R) · function `pair_sum(sorted, target)`

## What it is
In a **sorted** vector, find two positions `i < j` whose values add up to
`target`, in one pass.

## How it works
1. `i` starts at the left end, `j` at the right end.
2. While `i < j`: if `a[i] + a[j] == target`, return `c(i, j)` (0-based).
3. If the sum is too small, no pair with `a[i]` and anything left of `j` can
   reach the target, so `i` moves right; if too big, `j` moves left.
4. If the pointers meet, return `integer(0)`.

## Complexity
O(n) time, O(1) extra space (O(n²) for checking every pair).

## When to use it
Sorted input and a target sum or difference; the inner step of 3-sum.
For unsorted input use a hash set instead (or sort first).

## API
`pair_sum(sorted, target)`: `c(i, j)` 0-based with `i < j`, or `integer(0)`.

## Usage
```r
source("load_all.R")
pair_sum(c(1, 2, 4, 7, 11, 15), 15)   # 2 4  (4 + 11)
pair_sum(c(1, 2, 3), 7)               # integer(0)
```

## Common mistakes
* Running it on unsorted input: the "discard" rule is only valid when sorted.
* `while (i <= j)`: pairs an element with itself.
* Returning 1-based R positions; the shared fixtures are 0-based.

## How to run
[`pair_sum.R`](pair_sum.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/twopointers/pairsum/pair_sum.R
```
