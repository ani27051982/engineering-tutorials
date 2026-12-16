# Sorting

Every sort here returns a **new** array and never mutates its input. The
comparison sorts take an optional comparator with the `Array#sort` contract
(negative / 0 / positive); the default is numeric ascending, `ascending` from
[`comparators.js`](comparators.js). Remember that `[10, 9, 100].sort()` with no
comparator sorts as **strings**.

| Algorithm | Folder | Summary | Time (best / avg / worst) | Space | Stable |
|---|---|---|---|---|---|
| Bubble sort | `bubblesort/` (coming) | swap adjacent out-of-order pairs | O(n) / O(n^2) / O(n^2) | O(1) | yes |
| Selection sort | `selectionsort/` (coming) | repeatedly select the minimum | O(n^2) all cases | O(1) | no |
| Insertion sort | [insertionsort](insertionsort/README.md) | grow a sorted prefix | O(n) / O(n^2) / O(n^2) | O(1)* | yes |
| Merge sort | [mergesort](mergesort/README.md) | split, sort halves, merge | O(n log n) all cases | O(n) | yes |
| Quick sort | [quicksort](quicksort/README.md) | median-of-three, 3-way partition, smaller side first | O(n log n) / O(n log n) / O(n^2) | O(log n) | no |
| Heap sort | [heapsort](heapsort/README.md) | in-place max-heap, extract max | O(n log n) all cases | O(1)* | no |
| Counting sort | [countingsort](countingsort/README.md) | count integer occurrences | O(n + k) | O(k) | yes |
| Radix sort | `radixsort/` (coming) | stable counting sort per digit | O(d (n + b)) | O(n + b) | yes |
| Bucket sort | `bucketsort/` (coming) | scatter into buckets, sort each | O(n) avg / O(n^2) worst | O(n) | yes |
| Shell sort | `shellsort/` (coming) | insertion sort over shrinking gaps | gap-dependent, ~O(n^1.3) | O(1) | no |
| TimSort | `timsort/` (coming) | natural runs + insertion sort + merging | O(n) / O(n log n) / O(n log n) | O(n) | yes |

\* plus the O(n) copy made so the input is never mutated.

## When to use which
- Everyday code: the built-in `Array.prototype.sort` with a comparator (it is a stable TimSort in V8).
- Need stability: merge sort or insertion sort.
- Memory-tight with a hard O(n log n) bound: heap sort.
- Small integer range: counting sort.
