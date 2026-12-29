# Ternary search (R)

File: [`ternary_search.R`](ternary_search.R) · function `ternary_search(xs)`

## What it is
Find the maximum of a **unimodal** sequence: strictly increasing, then
strictly decreasing. Comparing the values at the two third-points tells which
third cannot contain the peak, so each step discards a third of the range.

## How it works
1. Empty: error. `lo = 0, hi = n - 1` (0-based).
2. While more than 3 elements remain (`hi - lo > 2`):
   `m1 = lo + (hi - lo) %/% 3`, `m2 = hi - (hi - lo) %/% 3`.
   * `items[m1] < items[m2]`: m1 is on the rising slope, the peak is right of
     m1: `lo = m1 + 1`.
   * otherwise the peak is left of m2: `hi = m2 - 1` (equality is only possible
     with the peak strictly between them, so this is safe).
3. Scan the last <= 3 elements; return the first index of the largest.

## Complexity
| Time | Extra space |
|---|---|
| O(log n) (log base 3/2 steps) | O(1) |

## When to use it
Peaks of unimodal arrays, and above all extrema of unimodal *functions* on a
real interval (best price, angle, parameter), where you can evaluate f
anywhere but have no derivative. For a sorted array, binary search on
"`a[i] < a[i+1]`" finds the same peak with fewer comparisons.

## API
`ternary_search(xs)`: 0-based index of the maximum; `tutorial_empty_error`
for an empty vector.

## Usage
```r
source("load_all.R")
ternary_search(c(1, 3, 5, 7, 6, 2))   # 3
ternary_search(1:10)                  # 9 (a monotone vector is unimodal too)
```

## Common mistakes
* Plateaus (equal neighbours) break the precondition: the comparison cannot
  tell which side the peak is on. `c(0, 0, 0, 0, 0, 0, 0, 9, 0)` returns 0;
  the function stays deterministic but is not meant for such input.
* Looping while `lo < hi` with `lo = m1` / `hi = m2` (without `+ 1` / `- 1`):
  when the range is 2 or 3 elements wide, m1 is `lo` and m2 is `hi`, so the
  range stops shrinking.
* Using it on data that is not unimodal at all.

## How to run
[`ternary_search.R`](ternary_search.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/searching/ternarysearch/ternary_search.R
```

## Related lessons
[binarysearch](../binarysearch/README.md),
[binarysearchonanswer](../binarysearchonanswer/README.md).
