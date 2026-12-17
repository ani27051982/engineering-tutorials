# Insertion sort (R)

File: [`insertion_sort.R`](insertion_sort.R) · functions `insertion_sort(xs)`,
`insertion_sort_by_key(records, key)`

## What it is
The way most people sort a hand of cards: keep a sorted prefix and slide
each new element left until it sits in the right place.

## How it works
1. Treat the first element as a sorted prefix of length 1.
2. Take the next element (`key`) and remember it.
3. Walk left through the prefix; every element larger than `key` moves one
   place right, opening a gap.
4. Drop `key` into the gap. The prefix is now one longer and still sorted.
5. Repeat until the prefix is the whole vector.

## Complexity
| Best | Average | Worst | Extra space | Stable |
|---|---|---|---|---|
| O(n) (already sorted) | O(n²) | O(n²) (reversed) | O(1) | yes |

## When to use it
Tiny inputs, nearly sorted inputs, and as the base case of hybrid sorts
(Timsort and many quick sorts switch to it below ~16 elements).

## API
`insertion_sort(xs)`: numeric vector or list of numbers → new ascending
numeric vector. `NA` or non-numeric input → `tutorial_value_error`.
`insertion_sort_by_key(records, key = core_first_field)`: the records (a
list) reordered by `key(record)` only, stably; the keys are sorted while
each key's original position travels with it (see
[`../core_sort_keys.R`](../core_sort_keys.R)).

## Usage
```r
source("load_all.R")
insertion_sort(c(5, 2, 4, 6, 1, 3))   # 1 2 3 4 5 6
insertion_sort_by_key(list(list(2, "x"), list(1, "y"), list(2, "z")))   # (1,y) (2,x) (2,z)
```

## Common mistakes
* `for (i in 2:length(a))` breaks for length 0 or 1 (`2:1` counts down);
  use `seq_along(a)[-1]`.
* Swapping at every step instead of shifting: same result, three times the writes.
* Using `>=` instead of `>` in the shift loop: equal keys jump over each
  other and the sort is no longer stable.

## How to run
[`insertion_sort.R`](insertion_sort.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/sorting/insertionsort/insertion_sort.R
```
