# Merge sort (R)

File: [`merge_sort.R`](merge_sort.R) · functions `merge_sort(xs)`,
`merge_sort_by_key(records, key)` and the helper `merge_sorted(left, right)`

## What it is
Divide and conquer: split the vector in half, sort each half recursively,
then merge the two sorted halves in one linear pass.

## How it works
1. A vector of length 0 or 1 is already sorted.
2. Split at `mid = length %/% 2` into a left and a right half.
3. Sort both halves with `merge_sort`.
4. Merge: compare the front elements of the two halves, copy the smaller
   (the LEFT one on ties, which keeps the sort stable), advance that side,
   and copy whatever is left once one side runs out.

## Complexity
| Best | Average | Worst | Extra space | Stable |
|---|---|---|---|---|
| O(n log n) | O(n log n) | O(n log n) | O(n) | yes |

Recursion depth is only log2(n), so even a million elements stay far below
R's nesting limit.

## When to use it
When you need a guaranteed O(n log n) and a stable sort (sorting records by
one key after another), or when data arrives as sorted runs or streams
(external sorting of files that do not fit in memory).

## API
`merge_sort(xs)`: new ascending numeric vector. `merge_sorted(left, right)`:
merges two already sorted vectors. `merge_sort_by_key(records, key =
core_first_field)`: the records (a list) reordered by `key(record)` only,
stably; it merge-sorts the records' positions by key with the same
"left wins ties" rule.

## Usage
```r
source("load_all.R")
merge_sort(c(38, 27, 43, 3, 9, 82, 10))   # 3 9 10 27 38 43 82
merge_sorted(c(1, 4), c(2, 3))            # 1 2 3 4
merge_sort_by_key(list(list(2, "x"), list(1, "y"), list(2, "z")))   # (1,y) (2,x) (2,z)
```

## Common mistakes
* `<` instead of `<=` in the merge: equal keys come from the right first and
  the sort is no longer stable.
* Forgetting to copy the leftover tail of one side.
* Growing the output with `c(out, x)` in a loop: O(n²) in R. Preallocate.

## How to run
[`merge_sort.R`](merge_sort.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/sorting/mergesort/merge_sort.R
```
