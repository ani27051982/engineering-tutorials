# Bubble sort (R)

File: [`bubble_sort.R`](bubble_sort.R) · functions `bubble_sort(xs, on_pass = NULL)`,
`bubble_sort_by_key(records, key)`

## What it is
The simplest exchange sort: sweep through the vector swapping neighbours that
are out of order. After each sweep ("pass") the largest remaining value has
bubbled up to the end, so the sorted tail grows by one.

## How it works
1. `end = n`. While `end > 1`:
2. For `i = 1 .. end - 1`: if `a[i + 1] < a[i]` (strictly), swap them.
3. If the pass made no swap, the vector is sorted: stop (early exit).
4. Otherwise the maximum of `a[1..end]` is now at `end`: `end = end - 1`.

Both functions share one routine that sorts the keys while carrying each
key's original position; `bubble_sort` returns the sorted keys,
`bubble_sort_by_key` returns the records in that order.

## Complexity
| Best | Average | Worst | Extra space | Stable |
|---|---|---|---|---|
| O(n) (sorted: one pass) | O(n²) | O(n²) | O(1) (+ O(n) positions) | yes |

## When to use it
Teaching, and tiny or almost-sorted inputs where its one-pass check is
handy. **Not** for real workloads: it makes about as many swaps as there are
inversions, far more than insertion sort's shifts cost in practice.

## API
| Function | Returns |
|---|---|
| `bubble_sort(xs, on_pass = NULL)` | new ascending numeric vector; `on_pass()` is called after every pass |
| `bubble_sort_by_key(records, key = core_first_field)` | the records reordered by `key(record)`, stably |

## Usage
```r
source("load_all.R")
bubble_sort(c(5, 1, 4, 2, 8))                       # 1 2 4 5 8
passes <- 0
bubble_sort(1:10, on_pass = function() passes <<- passes + 1); passes   # 1
bubble_sort_by_key(list(list(2, "x"), list(1, "y"), list(2, "z")))      # (1,y) (2,x) (2,z)
```

## Common mistakes
* Swapping on `<=` instead of `<`: equal keys swap and the sort is no
  longer stable (and never stops early on equal neighbours).
* Forgetting the early exit: sorted input still costs n - 1 passes (named
  regression `bubble_sort_no_early_exit`).
* Writing `for (i in 1:(end - 1))` when `end` can be 1: in R `1:0` is
  `c(1, 0)`, not empty. Use `seq_len()`.

## How to run
[`bubble_sort.R`](bubble_sort.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/sorting/bubblesort/bubble_sort.R
```

## Related lessons
[insertionsort](../insertionsort/README.md) (same O(n²) class, fewer writes),
[selectionsort](../selectionsort/README.md), [shellsort](../shellsort/README.md).
