# Selection sort

## What it is
Repeatedly **select** the smallest element of the unsorted part and swap it to
the front of that part. Returns a **new** list.

```python
selection_sort(items: Sequence[C]) -> list[C]   # C: anything ordered with <
```

## How it works
1. Copy the input. For `i = 0, 1, ..., n - 1`:
2. Scan `a[i:]` for its minimum. Only a strictly smaller element replaces the
   current candidate, so the **first** minimum wins ties.
3. Swap that minimum into `a[i]`.
4. Invariant: `a[0:i+1]` now holds the `i + 1` smallest elements, in order.

## Complexity
| Best | Average | Worst | Swaps | Extra space | Stable |
|---|---|---|---|---|---|
| O(n²) | O(n²) | O(n²) | ≤ n − 1 | O(1) beyond the copy | **no** |

It always scans the whole suffix, so even sorted input costs O(n²).

## When to use it
* When **writes are expensive** (flash memory, huge records): at most `n − 1` swaps.
* Teaching the "select the next element" idea that heap sort makes fast.
* Not when you need stability or speed.

## Usage
```python
from algorithms.sorting.selectionsort import selection_sort

assert selection_sort([64, 25, 12, 22, 11]) == [11, 12, 22, 25, 64]
```

## Common mistakes
* Believing it is stable: `[2a, 2b, 1]` becomes `[1, 2b, 2a]` because the swap
  carries `2a` over `2b`.
* Swapping every time a smaller element is seen during the scan (that is a
  slow bubble sort); remember the index and swap once.
* Starting the inner loop at `i` instead of `i + 1` (harmless but wasteful).

## How to run
Run the demo in `main()` at the end of `selection_sort.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.sorting.selectionsort.selection_sort
```

## Related lessons
[heapsort](../heapsort/README.md) (selection with a heap), [bubblesort](../bubblesort/README.md).
