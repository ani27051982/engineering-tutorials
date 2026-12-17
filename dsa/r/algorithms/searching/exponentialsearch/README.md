# Exponential search (R)

File: [`exponential_search.R`](exponential_search.R) · function `exponential_search(xs, target)`

## What it is
Also called galloping or doubling search: probe positions 1, 2, 4, 8, ...
until the value there is no longer below the target, then binary-search the
last doubling step. Returns the LEFTMOST index (0-based) or -1.

## How it works
1. Empty vector: -1. `bound = 1`.
2. While `bound < n` and `items[bound] < target`: `bound = bound * 2`.
3. Every index below `bound %/% 2` was passed over and holds a smaller value,
   so run a lower bound on the half-open range
   `[bound %/% 2, min(bound, n - 1) + 1)`.
4. Return that index if it is inside the vector and holds the target, else -1.

## Complexity
| Time | Extra space |
|---|---|
| O(log i), i = position of the answer | O(1) |

## When to use it
Unbounded or very long sorted sequences when the target is probably near
the front (searching a stream, or Timsort's "galloping" merges). It never
costs more than about twice a binary search.

## API
`exponential_search(xs, target)`: 0-based index of the first occurrence or
-1; `tutorial_value_error` for `NA` input or a bad target.

## Usage
```r
source("load_all.R")
exponential_search(c(2, 3, 4, 10, 40, 41, 42), 10)   # 3
```

## Common mistakes
* Starting the final search at `bound` instead of `bound %/% 2`, or starting
  the doubling at index 1 without the range including index 0 (named
  regression `exponential_search_skips_index_zero_or_last`).
* Searching `[bound %/% 2, bound)` without capping at `n - 1`: reads past
  the end.
* Stopping the doubling on `items[bound] <= target` and losing the leftmost copy.

## How to run
[`exponential_search.R`](exponential_search.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/searching/exponentialsearch/exponential_search.R
```

## Related lessons
[binarysearch](../binarysearch/README.md) (the second phase),
[jumpsearch](../jumpsearch/README.md), [timsort](../../sorting/timsort/README.md).
