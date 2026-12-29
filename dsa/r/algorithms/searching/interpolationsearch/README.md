# Interpolation search (R)

File: [`interpolation_search.R`](interpolation_search.R) · function `interpolation_search(xs, target)`

## What it is
Binary search always probes the middle. Interpolation search probes where
the target *should* be if the values grew evenly, like opening a phone book
near the back for "Williams". It returns the LEFTMOST index (0-based) or -1.

## How it works
1. Window `[lo, hi] = [0, n - 1]`.
2. While `lo <= hi` and `items[lo] <= target <= items[hi]`:
   * if `items[hi] == items[lo]` the whole window equals the target: probe
     `pos = lo` (no division by zero);
   * else `pos = lo + ((target - items[lo]) * (hi - lo)) %/% (items[hi] - items[lo])`;
   * hit: step left while the previous element also equals the target, return `pos`;
   * `items[pos] < target`: `lo = pos + 1`, else `hi = pos - 1`.
3. Loop ends: -1.

The numerator is >= 0 and the denominator > 0, so floor division gives the
same probe in every language.

## Complexity
| Best | Expected (uniform values) | Worst | Extra space |
|---|---|---|---|
| O(1) | O(log log n) | O(n) (e.g. exponentially growing values) | O(1) |

## When to use it
Large sorted arrays of roughly evenly spread numbers (sequential ids,
timestamps at a steady rate). On skewed data it can be much slower than
binary search, so it is rarely the default.

## API
`interpolation_search(xs, target)`: 0-based index of the first occurrence
or -1; `tutorial_value_error` for `NA` input or a bad target.

## Usage
```r
source("load_all.R")
interpolation_search(c(10, 20, 30, 40, 50), 40)   # 3
interpolation_search(rep(7, 5), 7)                # 0 (no division by zero)
```

## Common mistakes
* Dividing by `items[hi] - items[lo]` when it is 0 (named regression
  `interpolation_search_all_equal_divides_by_zero`).
* R precedence: `%/%` binds tighter than `*`, so
  `(t - a[lo]) * (hi - lo) %/% d` computes `(hi - lo) %/% d` first. Put the
  product in parentheses.
* Probing outside `[lo, hi]` because the loop guard
  `items[lo] <= target <= items[hi]` was left out.
* Overflow of the product in fixed-width languages. R doubles are exact up to
  2^53; past that the probe is rounded, but it still lands in `[lo, hi]`.

## How to run
[`interpolation_search.R`](interpolation_search.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/searching/interpolationsearch/interpolation_search.R
```

## Related lessons
[binarysearch](../binarysearch/README.md), [jumpsearch](../jumpsearch/README.md).
