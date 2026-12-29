# Quickselect

## What it is
Find the **k-th smallest** value without sorting everything. `k` is 1-based: `k = 1` is
the minimum, `k = n` the maximum, and duplicates count separately, so the answer always
equals `sorted(items)[k - 1]`.

```python
quickselect(items: Sequence[int], k: int) -> int
```

Raises `ValueError` if `k < 1` or `k > len(items)` (an empty list always raises).
Works on a copy.

## How it works
1. Pivot = the last element of the current range `lo..hi`.
2. Lomuto partition: move every value `< pivot` to the front, then swap the pivot into
   position `store`. Now everything left of `store` is smaller, everything right is `>=`,
   and the pivot is exactly where it would be in the sorted list.
3. If `store == k - 1`, the pivot is the answer. If `store < k - 1`, continue on the right
   part only; otherwise on the left part only.
4. Repeat (a loop, not recursion).

Example: `[3, 2, 1, 5, 6, 4]`, `k = 2`. Pivot 4 lands at index 3; target index 1 is left;
range `[3, 2, 1]`, pivot 1 lands at index 0; target is right; range `[2, 3]`, pivot 3 lands at
index 2; target is left; range `[2]`, pivot 2 lands at index 1: **2**.

## Complexity
| Case | Time |
|---|---|
| average | O(n) (n + n/2 + n/4 + ... < 2n) |
| worst (e.g. sorted input, last-element pivot) | O(n²) |
| with median-of-medians pivot | O(n) guaranteed |

O(n) space for the copy (O(1) if you may reorder the input).

## When to use it
* Median, percentiles, "top k" thresholds on unsorted data.
* Use a random pivot (or `numpy.partition`, `std::nth_element`) in practice.
* If you need many order statistics of the same data, sort once instead.
* For the k smallest of a stream, a size-k heap (`heapq.nsmallest`) uses O(k) memory.

## Usage
```python
from algorithms.divideandconquer.quickselect import quickselect

assert quickselect([3, 2, 1, 5, 6, 4], 2) == 2
assert quickselect([3, 2, 3, 1, 2, 4, 5, 5, 6], 4) == 3
```

## Common mistakes
* Treating `k` as 0-based (off by one everywhere).
* Recursing into both sides: that is quick sort, O(n log n).
* A Hoare-style partition that never shrinks the range on all-equal input (infinite loop).
  Lomuto always removes the pivot from the range, so it terminates.
* Sorting or partitioning the caller's list in place by accident.

## How to run
Run the demo in `main()` at the end of `quickselect.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.divideandconquer.quickselect.quickselect
```

## Related lessons
[Quick sort](../../sorting/quicksort/README.md) (the same idea on both sides,
with a median-of-three pivot and a three-way partition),
[merge sort with inversions](../mergesort/README.md).
