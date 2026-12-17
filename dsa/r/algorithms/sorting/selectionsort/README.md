# Selection sort (R)

File: [`selection_sort.R`](selection_sort.R) · function `selection_sort(xs)`

## What it is
Repeatedly *select* the smallest value of the unsorted part and swap it to
the front of that part. The sorted prefix grows by one each step.

## How it works
1. For `i = 1 .. n - 1`:
2. Find the position `smallest` of the minimum of `a[i..n]` (the first one on
   ties: compare with strict `<`).
3. Swap `a[i]` and `a[smallest]`.

Invariant: before step i, `a[1..i-1]` holds the i - 1 smallest values in order.

## Complexity
| Best | Average | Worst | Extra space | Stable |
|---|---|---|---|---|
| O(n²) | O(n²) | O(n²) | O(1) | no |

Always n(n-1)/2 comparisons, but at most n - 1 swaps.

## When to use it
When writes are much more expensive than reads (e.g. flash memory), since
it does the fewest swaps of the simple sorts. Otherwise insertion sort is
better: it adapts to nearly sorted input and is stable.

## API
`selection_sort(xs)`: new ascending numeric vector.

## Usage
```r
source("load_all.R")
selection_sort(c(64, 25, 12, 22, 11))   # 11 12 22 25 64
```

## Common mistakes
* Assuming it is stable: the long swap jumps an element over equal ones
  (`2a 2b 1` becomes `1 2b 2a`).
* `for (j in (i + 1):n)` is fine only because `i <= n - 1`; guard `n < 2`
  first, since `seq_len(n - 1)` with n = 0 is an error.
* Swapping inside the inner loop every time a smaller value appears: still
  correct, but it throws away selection sort's one advantage (few writes).

## How to run
[`selection_sort.R`](selection_sort.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/sorting/selectionsort/selection_sort.R
```

## Related lessons
[bubblesort](../bubblesort/README.md), [insertionsort](../insertionsort/README.md),
[heapsort](../heapsort/README.md) (selection sort with a heap to find the maximum fast).
