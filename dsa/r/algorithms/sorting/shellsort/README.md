# Shell sort (R)

File: [`shell_sort.R`](shell_sort.R) · function `shell_sort(xs)`

## What it is
Insertion sort that first moves elements over long distances. It sorts
the elements that are `gap` apart, for shrinking gaps, finishing with gap 1
(a plain insertion sort on an almost sorted vector).

## How it works
Gap sequence used here: Shell's original `n %/% 2, n %/% 4, ..., 1`.
1. For each gap: for `i = gap + 1 .. n`, take `x = a[i]` and shift the
   elements `a[i - gap], a[i - 2*gap], ...` that are greater than `x` one
   gap to the right; drop `x` into the hole.
2. Halve the gap and repeat until a pass with gap 1 is done.

The last pass is an ordinary insertion sort, so the result is always sorted;
the earlier passes only make that last pass cheap.

## Complexity
| Best | Average | Worst | Extra space | Stable |
|---|---|---|---|---|
| O(n log n) | about O(n^1.5) on random data | O(n²) with Shell's gaps | O(1) | no |

Better gap sequences (Knuth's 1, 4, 13, 40, ...; Ciura's 1, 4, 10, 23, 57,
...) reach about O(n^1.5) or better; any sequence ending in 1 gives the same
output.

## When to use it
Embedded or memory-tight code that needs something much faster than O(n²)
in practice with no extra memory and a few lines of code. When you need a
guaranteed O(n log n) or stability, use merge sort or heap sort.

## API
`shell_sort(xs)`: new ascending numeric vector.

## Usage
```r
source("load_all.R")
shell_sort(c(23, 12, 1, 8, 34, 54, 2, 3))   # 1 2 3 8 12 23 34 54
```

## Common mistakes
* A gap sequence that does not end with 1: the vector is only gap-sorted.
* Comparing with `a[j - 1]` instead of `a[j - gap]` inside a gapped pass.
* Expecting stability: elements jump over equal ones.

## How to run
[`shell_sort.R`](shell_sort.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/sorting/shellsort/shell_sort.R
```

## Related lessons
[insertionsort](../insertionsort/README.md) (the gap-1 pass),
[timsort](../timsort/README.md) (also builds on insertion sort for small pieces).
