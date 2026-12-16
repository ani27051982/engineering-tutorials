# Sorting (R)

File: [`sorting.R`](sorting.R) · functions `insertion_sort`, `merge_sort`,
`quick_sort`, `heap_sort`, `counting_sort`

## Concept
Five ways to put numbers in ascending order. All five take a numeric vector
(or a list of numbers) and return a **new** sorted numeric vector; the input
is never changed. In everyday R you would call `sort()`; these are here to
show the ideas.

* **Insertion sort:** grow a sorted prefix, sliding each new element left into place.
* **Merge sort:** split in half, sort each half, merge the two sorted halves.
* **Quick sort:** pick a pivot, partition into `< pivot | == pivot | > pivot`,
  sort the outer parts. Median-of-three pivot; recurse on the smaller part
  and loop on the larger one, so the recursion depth is at most log2(n).
* **Heap sort:** build a max-heap inside the vector, then repeatedly move the
  maximum to the end.
* **Counting sort:** count each whole-number value, then write them back in
  order. No comparisons at all.

## When to use
| Algorithm | Pick it when |
|---|---|
| insertion | tiny or nearly sorted inputs; as the base case of hybrid sorts |
| merge | you need a stable sort and guaranteed O(n log n) |
| quick | general purpose, in place, fastest on average |
| heap | guaranteed O(n log n) with O(1) extra space |
| counting | whole numbers in a small range (ages, scores) |

## Complexity
| Algorithm | Best | Average | Worst | Extra space | Stable |
|---|---|---|---|---|---|
| insertion | O(n) | O(n²) | O(n²) | O(1) | yes |
| merge | O(n log n) | O(n log n) | O(n log n) | O(n) | yes |
| quick | O(n log n) | O(n log n) | O(n²) (unlikely with median-of-three) | O(log n) | no |
| heap | O(n log n) | O(n log n) | O(n log n) | O(1) | no |
| counting | O(n + k) | O(n + k) | O(n + k) | O(k) | yes |

k = max − min + 1.

## API
Each function: `f(xs)` → new sorted numeric vector. Non-numeric input or `NA`
signals `tutorial_value_error`; `counting_sort` also rejects fractions.

## Usage
```r
source("load_all.R")
xs <- c(29, -3, 14, 0, 14)
merge_sort(xs)     # -3 0 14 14 29
quick_sort(xs)     # same
xs                 # unchanged: 29 -3 14 0 14
counting_sort(c(3, 1, 2))  # 1 2 3
```

## R notes
* R arguments are copy-on-modify, so writing into the argument inside the
  function never changes the caller's vector. The other languages must copy
  explicitly.
* In-place algorithms keep the working vector `a` as a local of the outer
  function and let nested helpers write with `<<-`, which R does in place.
  Passing the vector into a helper and returning it would copy it every call.

## Common mistakes
* First-element pivot on sorted input: O(n²) time and n-deep recursion (R
  then fails with a C stack error). Guarded by a named regression test.
* Two-way partitioning with many equal keys: also O(n²). Three-way
  partitioning keeps it fast.
* Using `<` instead of `<=` when merging, which makes merge sort unstable.
* Forgetting the empty and single-element cases (`2:length(x)` is `2:1` in R
  when the length is 1; use `seq_along(x)[-1]`).
