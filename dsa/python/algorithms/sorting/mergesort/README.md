# Merge sort

## What it is
Divide and conquer: split the list into halves, sort each half, merge the two
sorted halves. This version is **bottom-up** (no recursion). Returns a **new** list.

```python
merge_sort(items: Sequence[C]) -> list[C]   # C: anything ordered with <
merge_sort(items: Sequence[T], *, key: Callable[[T], C]) -> list[T]
```

`key` works like the `key` of `sorted()`: only `key(item)` is compared, and ties
keep their input order (stable), so records can be sorted by one field.

## How it works
1. Treat the input as `n` sorted runs of length `width = 1`.
2. Walk the list in steps of `2 * width`; merge each pair of neighbouring runs
   `[lo, mid)` and `[mid, hi)` into one sorted run.
3. Merging: compare the heads of both runs, take the smaller one; on a tie take
   from the **left** run (that is what makes the sort stable). Append the leftovers.
4. Double `width` and repeat until one run covers the whole list.

The top-down recursive version does the same merges in a different order. We
avoid it because CPython stops at about 1000 nested calls.

## Complexity
| Best | Average | Worst | Extra space | Stable |
|---|---|---|---|---|
| O(n log n) | O(n log n) | O(n log n) | O(n) | yes |

`log n` passes, each touching every element once.

## When to use it
* You need guaranteed O(n log n) **and** stability (sorting records by a key).
* Linked lists (merging needs no random access) and external sorting of data larger than memory.
* Not when memory is tight: heap sort sorts in O(1) extra space.

## Usage
```python
from algorithms.sorting.mergesort import merge_sort

assert merge_sort([29, -3, 14, 0, 14]) == [-3, 0, 14, 14, 29]
assert merge_sort(["pear", "fig", "apple"]) == ["apple", "fig", "pear"]
assert merge_sort([[2, "b"], [1, "x"], [2, "a"]], key=lambda r: r[0]) == [[1, "x"], [2, "b"], [2, "a"]]
```

## Common mistakes
* Taking from the right run on ties (`<=` in the wrong place): the sort is no longer stable.
* Forgetting to append the leftover tail of one run after the other is exhausted.
* Off-by-one on the last, shorter run: clamp `mid` and `hi` to `n`.
* A recursive version in Python on very large inputs is fine depth-wise (log n), but
  slicing `items[:mid]` at every level copies O(n log n) elements in total.

## How to run
Run the demo in `main()` at the end of `merge_sort.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.sorting.mergesort.merge_sort
```
