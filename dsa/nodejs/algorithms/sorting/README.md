# Sorting

Every sort here returns a **new** array and never mutates its input. The
comparison sorts take an optional comparator with the `Array#sort` contract
(negative / 0 / positive); the default is numeric ascending, `ascending` from
[`comparators.js`](comparators.js). Remember that `[10, 9, 100].sort()` with no
comparator sorts as **strings**.

| Algorithm | Folder | Summary | Time (best / avg / worst) | Space | Stable |
|---|---|---|---|---|---|
| Bubble sort | [bubblesort](bubblesort/README.md) | swap adjacent out-of-order pairs | O(n) / O(n^2) / O(n^2) | O(1) | yes |
| Selection sort | [selectionsort](selectionsort/README.md) | repeatedly select the minimum | O(n^2) all cases | O(1) | no |
| Insertion sort | [insertionsort](insertionsort/README.md) | grow a sorted prefix | O(n) / O(n^2) / O(n^2) | O(1)* | yes |
| Merge sort | [mergesort](mergesort/README.md) | split, sort halves, merge | O(n log n) all cases | O(n) | yes |
| Quick sort | [quicksort](quicksort/README.md) | median-of-three, 3-way partition, smaller side first | O(n log n) / O(n log n) / O(n^2) | O(log n) | no |
| Heap sort | [heapsort](heapsort/README.md) | in-place max-heap, extract max | O(n log n) all cases | O(1)* | no |
| Counting sort | [countingsort](countingsort/README.md) | counts, prefix sums, place right to left | O(n + k) | O(n + k) | yes |
| Radix sort | [radixsort](radixsort/README.md) | LSD base 10, keys shifted by min, stable pass per digit | O(d (n + b)) | O(n + b) | yes |
| Bucket sort | [bucketsort](bucketsort/README.md) | n buckets over [min, max], insertion sort each | O(n) avg / O(n^2) worst | O(n) | yes |
| Shell sort | [shellsort](shellsort/README.md) | insertion sort over Shell's gaps n/2, n/4, ..., 1 | O(n^1.3) typical / O(n^2) worst | O(1) | no |
| TimSort | [timsort](timsort/README.md) | natural runs, binary insertion to 32, balanced merges | O(n) / O(n log n) / O(n log n) | O(n) | yes |

\* plus the O(n) copy made so the input is never mutated.

## Key-based sorts and stability
Counting, radix and bucket sort index arrays by the key, so they take an optional
integer **key extractor** instead of a comparator: `radixSort(records, (r) => r[0])`.
The stable sorts (bubble, insertion, merge, counting, radix, Tim; bucket sort happens
to be stable too) keep records with equal keys in input order; selection, quick, heap
and shell sort do not.

## When to use which
- Everyday code: the built-in `Array.prototype.sort` with a comparator (it is a stable TimSort in V8).
- Need stability: merge sort, Timsort, or insertion sort for small inputs.
- Memory-tight with a hard O(n log n) bound: heap sort.
- Small integer range: counting sort. Many integers with few digits: radix sort.
- Uniformly spread integer keys: bucket sort.
- Nearly sorted data: insertion sort (tiny) or Timsort (any size).
