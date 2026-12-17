# Quickselect (R)

File: [`quickselect.R`](quickselect.R) · function `quickselect(items, k)`

## What it is
The k-th smallest value of an unsorted vector (**k is 1-based**: `k = 1` is
the minimum, `k = n` the maximum) without sorting everything. It equals
`sort(items)[k]`; duplicates count separately.

## How it works
1. Work on a copy; the current range is `lo..hi`.
2. Pivot: the value in the middle of the range (this keeps sorted and
   reverse-sorted input fast).
3. Three-way partition into `< pivot | == pivot | > pivot` (Dutch national
   flag).
4. If `k` falls inside the `==` block, the pivot is the answer. Otherwise
   continue in the `<` block or the `>` block only, in a loop.
Unlike quicksort, only one side is ever processed, so the expected work is
`n + n/2 + n/4 + ... = O(n)`.

## Complexity
| | Time | Space |
|---|---|---|
| average | O(n) | O(n) for the copy |
| worst case (bad pivots every time) | O(n²) | O(n) |
| median of medians pivot | O(n) worst case | O(n) |

## When to use it
Medians and percentiles of unsorted data, "top k" thresholds, the partition
step of introselect and of `nth_element` in C++.

## When not to
For many queries on the same data, sort once (O(n log n)) and index. For a
streaming top-k, a heap of size k is better. In R, `sort(x, partial = k)[k]`
does the same job in C.

## API
`quickselect(items, k)`: the k-th smallest value. The input is not modified.
`tutorial_value_error` when `k` is not a whole number in `1..length(items)`
(so empty input always fails).

## Usage
```r
source("load_all.R")
quickselect(c(3, 2, 1, 5, 6, 4), 2)        # 2
quickselect(c(3, 2, 3, 1, 2, 4, 5, 5, 6), 4)  # 3
```

## Common mistakes
* Treating `k` as 0-based.
* A two-way (Lomuto) partition on many equal values: one element per pass,
  O(n²); a careless Hoare partition can even loop forever.
* Recursing into both sides (that is quicksort, O(n log n)).

## How to run
[`quickselect.R`](quickselect.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/divideandconquer/quickselect/quickselect.R
```

## Related lessons
* [quicksort](../../sorting/quicksort/README.md): the same partition step.
* [mergesort (inversions)](../mergesort/README.md).
