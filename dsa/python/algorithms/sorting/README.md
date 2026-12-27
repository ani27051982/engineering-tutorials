# Sorting

Every sort here returns a **new** sorted list and never mutates its input.
Each algorithm has its own folder with code and a README.
`C` is anything ordered with `<`; counting-style sorts take integers.

| Algorithm | Status | One line | Time (best / avg / worst) | Extra space | Stable |
|---|---|---|---|---|---|
| [bubblesort](bubblesort/README.md) | ready | `bubble_sort`: swap adjacent out-of-order pairs, stop early when a pass makes no swap | O(n) / O(n²) / O(n²) | O(1) | yes |
| [selectionsort](selectionsort/README.md) | ready | `selection_sort`: repeatedly select the minimum of the unsorted suffix | O(n²) / O(n²) / O(n²) | O(1) | no |
| [insertionsort](insertionsort/README.md) | ready | `insertion_sort`: grow a sorted prefix one element at a time | O(n) / O(n²) / O(n²) | O(1) | yes |
| [mergesort](mergesort/README.md) | ready | `merge_sort`: merge sorted runs of width 1, 2, 4, ... (bottom-up) | O(n log n) all cases | O(n) | yes |
| [quicksort](quicksort/README.md) | ready | `quick_sort`: median-of-three pivot, three-way partition, recurse on smaller side | O(n log n) expected, O(n²) worst | O(log n) | no |
| [heapsort](heapsort/README.md) | ready | `heap_sort`: build a max-heap in place, move the max to the end | O(n log n) all cases | O(1) | no |
| [countingsort](countingsort/README.md) | ready | `counting_sort`: count keys, prefix sums, place right to left | O(n + k) | O(n + k) | yes |
| [radixsort](radixsort/README.md) | ready | `radix_sort`: stable distribution digit by digit (LSD, base 10, shift by min) | O(d · (n + b)) | O(n + b) | yes |
| [bucketsort](bucketsort/README.md) | ready | `bucket_sort`: n buckets over [min, max], insertion sort inside | O(n) avg, O(n²) worst | O(n) | yes* |
| [shellsort](shellsort/README.md) | ready | `shell_sort`: insertion sort over shrinking gaps n/2, n/4, ..., 1 | O(n log n) / about O(n^1.5) / O(n²) | O(1) | no |
| [timsort](timsort/README.md) | ready | `tim_sort`: natural runs, binary insertion to MIN_RUN, merge on a run stack | O(n) / O(n log n) / O(n log n) | O(n) | yes |

`k` = value range, `d` = digits, `b` = base. \* because each bucket is sorted stably.

## Stable sorts and `key`
The stable sorts (bubble, insertion, merge, counting, radix, bucket, tim) take a
keyword-only `key`, like `sorted()`: only `key(item)` is compared, so records with
equal keys keep their input order. Counting, radix and bucket sort need an
integer key. The shared `stability_cases` fixtures sort `[key, tag]` records with
`key=lambda r: r[0]`.

## Choosing
* Tiny or nearly sorted: insertion sort. Guaranteed O(n log n) and stable: merge sort or Timsort.
* Fastest in practice in memory: quick sort. O(1) extra memory with a guarantee: heap sort.
* Few writes: selection sort. Integers from a small range: counting sort;
  wider integer ranges: radix sort; uniformly spread keys: bucket sort.
* In real Python code: `sorted()` / `list.sort()` (Timsort).

## Usage
```python
from algorithms.sorting.mergesort import merge_sort
from algorithms.sorting.quicksort import quick_sort
from algorithms.sorting.timsort import tim_sort

assert merge_sort([3, 1, 2]) == quick_sort([3, 1, 2]) == tim_sort([3, 1, 2]) == [1, 2, 3]
assert tim_sort([[2, "b"], [1, "x"], [2, "a"]], key=lambda r: r[0]) == [[1, "x"], [2, "b"], [2, "a"]]
```
