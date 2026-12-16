# Sorting

Five algorithms, each returning a **new** sorted list and never mutating the input.

| Function | Idea | Best | Average | Worst | Extra space | Stable |
|---|---|---|---|---|---|---|
| `insertion_sort` | grow a sorted prefix | O(n) | O(n²) | O(n²) | O(1)* | yes |
| `merge_sort` | merge sorted runs (bottom-up) | O(n log n) | O(n log n) | O(n log n) | O(n) | yes |
| `quick_sort` | partition around a pivot | O(n log n) | O(n log n) | O(n²)** | O(log n) | no |
| `heap_sort` | max-heap, move max to the end | O(n log n) | O(n log n) | O(n log n) | O(1)* | no |
| `counting_sort` | count each integer value | O(n + k) | O(n + k) | O(n + k) | O(k) | yes |

\* beyond the copy we return. \*\* vanishingly unlikely with median-of-three and a three-way partition.
`k` is `max - min + 1`.

## When to use which
* **insertion sort**: tiny or nearly sorted inputs (real sorts switch to it below ~16 elements).
* **merge sort**: guaranteed O(n log n) and stability; linked lists; external sorting.
* **quick sort**: fastest in practice on arrays in memory; not stable.
* **heap sort**: O(n log n) worst case with O(1) extra memory.
* **counting sort**: integers from a small range (ages, scores).
* In real Python code: `sorted()` / `list.sort()` (Timsort: stable, adaptive, O(n log n)).

## How `quick_sort` stays safe
* **Median-of-three pivot** (first, middle, last): sorted and reverse-sorted input no longer pick the worst pivot.
* **Three-way partition** `< pivot | == pivot | > pivot`: many equal keys do not degrade to O(n²).
* **Recurse on the smaller side, loop on the larger**: stack depth is O(log n) whatever happens.

## API
```python
insertion_sort(items: Sequence[C]) -> list[C]
merge_sort(items: Sequence[C]) -> list[C]
quick_sort(items: Sequence[C]) -> list[C]
heap_sort(items: Sequence[C]) -> list[C]
counting_sort(items: Sequence[int]) -> list[int]
```
`C` is anything ordered with `<` (ints, strings, tuples, your own classes with `__lt__`).

## Usage
```python
from algorithms.sorting import merge_sort, quick_sort

data = [29, -3, 14, 0, 14]
assert merge_sort(data) == [-3, 0, 14, 14, 29]
assert data == [29, -3, 14, 0, 14]          # input untouched
assert quick_sort(["pear", "fig"]) == ["fig", "pear"]
```

## Common mistakes
* Mutating the caller's list when the contract says "return a new list".
* First/last-element pivot: O(n²) and a `RecursionError` on already sorted data (named regression test).
* Two-way partition on many duplicates: O(n²) again.
* Using `<=` vs `<` carelessly in merge: taking from the right on ties breaks stability.
* Counting sort on a huge value range: memory explodes.
