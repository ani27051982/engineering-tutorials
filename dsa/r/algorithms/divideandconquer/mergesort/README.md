# Merge sort: counting inversions (R)

File: [`merge_sort_count_inversions.R`](merge_sort_count_inversions.R) · function `merge_sort_count_inversions(items)`

## What it is
The divide-and-conquer view of merge sort: while sorting, count the
**inversions**, pairs of positions `i < j` with `items[i] > items[j]`.
The count measures how unsorted a list is (0 when sorted, n(n−1)/2 when
reversed); equal values are not an inversion. (The plain sort is the
[sorting/mergesort](../../sorting/mergesort/README.md) lesson; R names are
global, so this one is called `merge_sort_count_inversions`.)

## How it works
1. **Divide:** split the vector in half.
2. **Conquer:** sort and count each half recursively.
3. **Combine:** merge the two sorted halves. When the next value comes from
   the *right* half, it is smaller than every value still waiting in the
   left half, so add the number of remaining left values (not 1).
   On a tie take from the **left** (`<=`), so equal pairs are never counted.
4. Total = left count + right count + count found while merging.

## Complexity
| | Time | Space |
|---|---|---|
| `merge_sort_count_inversions` | O(n log n) | O(n) extra, recursion depth O(log n) |
| checking every pair | O(n²) | O(1) |

## When to use it
Measuring similarity of two rankings (Kendall tau distance), counting how
many swaps bubble/insertion sort would do, detecting nearly-sorted data.

## When not to
If you only need sorted output, use the plain merge sort or R's `sort()`.
For counting inversions under updates, a Fenwick tree over ranks fits better.

## API
`merge_sort_count_inversions(items)`: `list(sorted = <numeric>, inversions = <double>)`.
The input is not modified. `tutorial_value_error` for NA or non-numbers.

## Usage
```r
source("load_all.R")
merge_sort_count_inversions(c(2, 4, 1, 3, 5))
# $sorted 1 2 3 4 5, $inversions 3   (2>1, 4>1, 4>3)
merge_sort_count_inversions(c(2, 2, 2))$inversions   # 0
```

## Common mistakes
* `<` instead of `<=` in the merge: equal pairs get counted (`c(2, 2, 2, 2)` must be 0).
* Adding 1 instead of `length(left) - i + 1` when taking from the right.
* Naming it `merge_sort` in R: it would silently replace the sorting lesson's function.

## How to run
[`merge_sort_count_inversions.R`](merge_sort_count_inversions.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/divideandconquer/mergesort/merge_sort_count_inversions.R
```

## Related lessons
* [sorting/mergesort](../../sorting/mergesort/README.md): the plain sort.
* [quickselect](../quickselect/README.md), [closestpair](../closestpair/README.md): other divide-and-conquer lessons.
