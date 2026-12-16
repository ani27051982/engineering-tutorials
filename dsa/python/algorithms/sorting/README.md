# Sorting

Every sort here returns a **new** sorted list and never mutates its input.
Each algorithm has its own folder with code and a README.
`C` is anything ordered with `<`; counting-style sorts take integers.

| Algorithm | Status | One line | Time (best / avg / worst) | Extra space | Stable |
|---|---|---|---|---|---|
| bubblesort | coming | swap adjacent out-of-order pairs, stop early when a pass makes no swap | O(n) / O(n²) / O(n²) | O(1) | yes |
| selectionsort | coming | repeatedly select the minimum of the unsorted suffix | O(n²) / O(n²) / O(n²) | O(1) | no |
| [insertionsort](insertionsort/README.md) | ready | grow a sorted prefix one element at a time | O(n) / O(n²) / O(n²) | O(1) | yes |
| [mergesort](mergesort/README.md) | ready | merge sorted runs of width 1, 2, 4, ... (bottom-up) | O(n log n) all cases | O(n) | yes |
| [quicksort](quicksort/README.md) | ready | median-of-three pivot, three-way partition, recurse on smaller side | O(n log n) expected, O(n²) worst | O(log n) | no |
| [heapsort](heapsort/README.md) | ready | build a max-heap in place, move the max to the end | O(n log n) all cases | O(1) | no |
| [countingsort](countingsort/README.md) | ready | count each integer value, write them back in order | O(n + k) | O(k) | yes |
| radixsort | coming | stable counting sort digit by digit (LSD) | O(d · (n + b)) | O(n + b) | yes |
| bucketsort | coming | scatter into buckets by range, sort each, concatenate | O(n + k) avg, O(n²) worst | O(n + k) | yes* |
| shellsort | coming | insertion sort over shrinking gaps | depends on gaps, e.g. O(n^1.5) | O(1) | no |
| timsort | coming | find natural runs, extend with insertion sort, merge with galloping | O(n) / O(n log n) / O(n log n) | O(n) | yes |

`k` = value range, `d` = digits, `b` = base. \* if each bucket is sorted stably.

## Choosing
* Tiny or nearly sorted: insertion sort. Guaranteed O(n log n) and stable: merge sort.
* Fastest in practice in memory: quick sort. O(1) extra memory with a guarantee: heap sort.
* Integers from a small range: counting sort (or radix sort for wider ranges).
* In real Python code: `sorted()` / `list.sort()` (Timsort).

## Usage
```python
from algorithms.sorting.mergesort import merge_sort
from algorithms.sorting.quicksort import quick_sort

assert merge_sort([3, 1, 2]) == quick_sort([3, 1, 2]) == [1, 2, 3]
```
