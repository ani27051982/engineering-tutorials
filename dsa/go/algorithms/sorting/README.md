# Sorting (Go)

Every algorithm sits in its own folder (one Go package each) with code, unit
tests, a runnable example and a README. All sorts share one contract:
**return a new ascending slice, never modify the input, never return nil**.
Each sort's unit test checks that contract with
`sortcheck.Contract(t, YourSort[int])` from `internal/sortcheck`.

| Algorithm | Folder | Summary | Time (best / avg / worst) | Extra space | Stable |
|---|---|---|---|---|---|
| Bubble sort | [`bubblesort/`](bubblesort/README.md) | swap out-of-order neighbours, stop after a pass with no swap | O(n) / O(n^2) / O(n^2) | O(1) | yes |
| Selection sort | [`selectionsort/`](selectionsort/README.md) | swap the minimum of the suffix to the front; at most n-1 swaps | O(n^2) all cases | O(1) | no |
| Insertion sort | [`insertionsort/`](insertionsort/README.md) | grow a sorted prefix, slide each new element left | O(n) / O(n^2) / O(n^2) | O(1) | yes |
| Merge sort | [`mergesort/`](mergesort/README.md) | sort both halves, merge them | O(n log n) all cases | O(n) | yes |
| Quick sort | [`quicksort/`](quicksort/README.md) | median-of-three pivot, three-way partition, recurse on the smaller side | O(n log n) / O(n log n) / O(n^2) | O(log n) | no |
| Heap sort | [`heapsort/`](heapsort/README.md) | build a max-heap, move the max to the end | O(n log n) all cases | O(1) | no |
| Counting sort | [`countingsort/`](countingsort/README.md) | count each integer value, write them out in order | O(n + k) | O(n + k) | yes |
| Radix sort | [`radixsort/`](radixsort/README.md) | LSD base 10, stable digit passes, negatives shifted by the minimum | O(d (n + 10)) | O(n) | yes |
| Bucket sort | [`bucketsort/`](bucketsort/README.md) | n equal-width buckets over [min, max], insertion sort inside | O(n) / O(n) / O(n^2) | O(n) | yes |
| Shell sort | [`shellsort/`](shellsort/README.md) | gapped insertion sort, gaps n/2, n/4, ..., 1 | O(n log n) / ~O(n^1.5) / O(n^2) | O(1) | no |
| Timsort | [`timsort/`](timsort/README.md) | natural runs, MinRun 32 by binary insertion, stack-invariant merges | O(n) / O(n log n) / O(n log n) | O(n) | yes |

(Extra space excludes the output copy; `k` = max - min + 1; `d` = decimal
digits of max - min.)

## Stable sorting of records

The six stable sorts also sort records by one field, keeping equal keys in
input order:

| Sort | Stable API |
|---|---|
| Bubble sort | `bubblesort.BubbleSortFunc(xs, compare)` |
| Insertion sort | `insertionsort.InsertionSortFunc(xs, compare)` |
| Merge sort | `mergesort.MergeSortFunc(xs, compare)` |
| Timsort | `timsort.TimSortFunc(xs, compare)` |
| Counting sort | `countingsort.CountingSortByKey(xs, key)` |
| Radix sort | `radixsort.RadixSortByKey(xs, key)` |

`compare` follows `slices.SortFunc` (negative, zero, positive), so
`func(a, b rec) int { return cmp.Compare(a.key, b.key) }` sorts by `key`.
The integer sorts take a `key func(T) int` instead. (`bucketsort.BucketSortByKey`
happens to be stable too.)

## Which one?

| Situation | Pick |
|---|---|
| Tiny or nearly sorted input | insertion sort |
| Need stability or guaranteed O(n log n) | merge sort |
| General purpose, in memory | quick sort |
| O(n log n) worst case with O(1) extra space | heap sort |
| Integers from a small range | counting sort |
| Many integers with few digits | radix sort |
| Values spread evenly over a range | bucket sort |
| Partly sorted data, stability needed | Timsort |
| Fewest writes | selection sort |
| Real Go code | `slices.Sort` / `slices.SortFunc` (pdqsort) |
