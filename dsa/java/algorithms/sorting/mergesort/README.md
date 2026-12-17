# Merge sort (`MergeSort`)

Divide and conquer: split the list in half, sort each half recursively, then merge the two
sorted halves into one sorted list.

## How it works
1. A range of 0 or 1 elements is already sorted.
2. Otherwise split `[lo, hi)` at `mid = lo + (hi - lo) / 2`.
3. Sort `[lo, mid)` and `[mid, hi)` recursively.
4. Copy the range into a buffer and merge: repeatedly take the smaller front element of the two
   halves; on a tie take the **left** one (`<=`), which keeps equal elements in their original
   order.

## Complexity
| Best | Average | Worst | Extra space | Stable |
|---|---|---|---|---|
| O(n log n) | O(n log n) | O(n log n) | O(n) | yes |

There are log₂ n levels of splitting and each level merges n elements in total.

## When to use it
- You need a **guaranteed** O(n log n), whatever the input.
- You need a **stable** sort (sorting records by one key after another). Java's `List.sort` for
  objects is a merge sort variant (TimSort) for exactly this reason.
- Sorting linked lists or data on disk (external sorting), where sequential access is cheap.
- Avoid it when memory is tight: it needs an O(n) buffer.

## Usage
```java
import algorithms.sorting.mergesort.MergeSort;

List<Integer> sorted = MergeSort.mergeSort(List.of(5, 2, 9, 1)); // [1, 2, 5, 9]
```
`mergeSort(List<T>)` returns a **new** list and never modifies its input.

## Common mistakes
- Using `<` instead of `<=` when merging: equal elements from the right half overtake the left
  ones, so the sort is no longer stable.
- Allocating a new buffer in every recursive call (O(n log n) allocations); allocate one buffer
  once and reuse it.
- `(lo + hi) / 2` overflowing for very large indices; write `lo + (hi - lo) / 2`.

## How to run
`MergeSort` has a `main` that demonstrates this lesson and prints each step. From the repository
root:
```bash
cd dsa/java
make run CLASS=algorithms.sorting.mergesort.MergeSort
# or, without make:
mvn -q compile && java -cp target/classes algorithms.sorting.mergesort.MergeSort
```
