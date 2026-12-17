# Bubble sort

## What it is
The simplest exchange sort: walk the list, swap every adjacent pair that is out
of order, repeat. Large elements "bubble" to the end. Returns a **new** list.

```python
bubble_sort(items: Sequence[C]) -> list[C]                              # C: ordered with <
bubble_sort(items: Sequence[T], *, key: Callable[[T], C]) -> list[T]    # stable, by key
```

## How it works
1. Copy the input. Let `end = n - 1`.
2. One **pass**: for `i = 0 .. end - 1`, if `a[i + 1] < a[i]` (strictly) swap them.
3. After the pass the largest remaining element sits at `end` for good, so
   the next pass stops one earlier (`end -= 1`). This is the invariant: `a[end:]`
   is sorted and holds the largest elements.
4. If a pass made **no swap**, every neighbour pair is in order, so the list
   is sorted: stop early. Sorted input therefore costs one pass, O(n).

## Complexity
| Best (sorted) | Average | Worst (reversed) | Extra space | Stable |
|---|---|---|---|---|
| O(n) | O(n²) | O(n²) | O(1) beyond the copy | yes |

## When to use it
* Teaching: the idea of an invariant and of early exit.
* Detecting "is this already sorted?" in one pass while sorting tiny inputs.
* Practically never otherwise: insertion sort does fewer writes on the same
  inputs; use `sorted()` in real code.

## Usage
```python
from algorithms.sorting.bubblesort import bubble_sort

assert bubble_sort([5, 1, 4, 2, 8]) == [1, 2, 4, 5, 8]
assert bubble_sort([[2, "b"], [1, "x"], [2, "a"]], key=lambda r: r[0]) == [[1, "x"], [2, "b"], [2, "a"]]
```

## Common mistakes
* Swapping on `<=`: equal elements swap places and the sort is no longer stable.
* No early exit: sorted input still costs O(n²) (a named regression test counts the comparisons).
* Not shrinking `end`: correct, but every pass re-checks the already placed tail.

## How to run
Run the demo in `main()` at the end of `bubble_sort.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.sorting.bubblesort.bubble_sort
```

## Related lessons
[insertionsort](../insertionsort/README.md), [selectionsort](../selectionsort/README.md), [shellsort](../shellsort/README.md).
