# Heap sort

## What it is
Builds a binary **max-heap** inside the list, then repeatedly moves the largest
element to the end. Returns a **new** list (sorted in place inside the copy).

```python
heap_sort(items: Sequence[C]) -> list[C]   # C: anything ordered with <
```

## How it works
1. View the list as a complete binary tree: the children of index `i` are
   `2i + 1` and `2i + 2`.
2. **Heapify**: for every parent from `n // 2 - 1` down to `0`, *sift down*: swap
   it with its larger child until neither child is larger. Leaves are already heaps.
3. Now `a[0]` is the maximum. Swap it with the last element of the heap, shrink
   the heap by one, and sift the new root down.
4. Repeat until the heap has one element. The tail of the list fills up with the
   largest values in order.

## Complexity
| Best | Average | Worst | Extra space | Stable |
|---|---|---|---|---|
| O(n log n) | O(n log n) | O(n log n) | O(1) beyond the copy | no |

Heapify alone is O(n); each of the `n` extractions costs O(log n).

## When to use it
* Guaranteed O(n log n) with O(1) extra memory (embedded systems, introsort's fallback).
* Not when stability matters, and usually slower than quick sort in practice (poor cache locality).
* For "top k" or a running minimum, use a heap directly (`heapq`), not a full sort.

## Usage
```python
from algorithms.sorting.heapsort import heap_sort

assert heap_sort([4, 10, 3, 5, 1]) == [1, 3, 4, 5, 10]
```

## Common mistakes
* Sifting down against the whole list instead of the shrinking heap size.
* Building the heap top-down with sift-down from index 0: it must go from the last parent upward.
* Using a min-heap and expecting ascending order in place: you get descending order.

## How to run
Run the demo in `main()` at the end of `heap_sort.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.sorting.heapsort.heap_sort
```
