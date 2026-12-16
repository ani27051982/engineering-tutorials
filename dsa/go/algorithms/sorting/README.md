# Sorting (Go)

Every algorithm sits in its own folder (one Go package each) with code, unit
tests, a runnable example and a README. All sorts share one contract:
**return a new ascending slice, never modify the input, never return nil**.
Each sort's unit test checks that contract with
`sortcheck.Contract(t, YourSort[int])` from `internal/sortcheck`.

| Algorithm | Folder | Summary | Time (best / avg / worst) | Extra space | Stable |
|---|---|---|---|---|---|
| Bubble sort | `bubblesort/` | coming | | | |
| Selection sort | `selectionsort/` | coming | | | |
| Insertion sort | [`insertionsort/`](insertionsort/README.md) | grow a sorted prefix, slide each new element left | O(n) / O(n^2) / O(n^2) | O(1) | yes |
| Merge sort | [`mergesort/`](mergesort/README.md) | sort both halves, merge them | O(n log n) all cases | O(n) | yes |
| Quick sort | [`quicksort/`](quicksort/README.md) | median-of-three pivot, three-way partition, recurse on the smaller side | O(n log n) / O(n log n) / O(n^2) | O(log n) | no |
| Heap sort | [`heapsort/`](heapsort/README.md) | build a max-heap, move the max to the end | O(n log n) all cases | O(1) | no |
| Counting sort | [`countingsort/`](countingsort/README.md) | count each integer value, write them out in order | O(n + k) | O(n + k) | yes |
| Radix sort | `radixsort/` | coming | | | |
| Bucket sort | `bucketsort/` | coming | | | |
| Shell sort | `shellsort/` | coming | | | |
| Timsort | `timsort/` | coming | | | |

(Extra space excludes the output copy; `k` = max - min + 1.)

## Which one?

| Situation | Pick |
|---|---|
| Tiny or nearly sorted input | insertion sort |
| Need stability or guaranteed O(n log n) | merge sort |
| General purpose, in memory | quick sort |
| O(n log n) worst case with O(1) extra space | heap sort |
| Integers from a small range | counting sort |
| Real Go code | `slices.Sort` / `slices.SortFunc` (pdqsort) |
