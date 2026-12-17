# Shell sort

## What it is
Insertion sort generalised to **gaps**: first sort elements that are far apart,
then closer, finally neighbours. Returns a **new** list.

```python
shell_sort(items: Sequence[C]) -> list[C]   # C: anything ordered with <
shell_gaps(n: int) -> list[int]             # the gap sequence used: n//2, n//4, ..., 1
```

## How it works
1. Gaps are Shell's original sequence `n // 2, n // 4, ..., 1`.
2. For each gap `g`: run an insertion sort in which every element is compared
   with the one `g` places to its left and shifted by `g` (a "gapped" insertion
   sort). Afterwards the list is **g-sorted**: `a[i - g] <= a[i]` for all `i >= g`.
3. The final gap is always 1, a plain insertion sort, which guarantees a
   sorted result whatever happened before. The earlier passes only make it fast:
   they move far-away elements in a few long jumps, so the last pass has little left to do.

## Complexity
| Gaps | Worst | Typical | Extra space | Stable |
|---|---|---|---|---|
| n/2, n/4, ..., 1 (used here) | O(n²) | about O(n^1.5) | O(1) beyond the copy | **no** |
| Knuth (1, 4, 13, 40, ...) | O(n^1.5) | faster | O(1) | no |

Any sequence ending in 1 gives the same sorted output; only the speed changes.

## When to use it
* Embedded code: in-place, no recursion, tiny code size, decent speed for medium n.
* Not when you need stability or guaranteed O(n log n).

## Usage
```python
from algorithms.sorting.shellsort import shell_gaps, shell_sort

assert shell_gaps(10) == [5, 2, 1]
assert shell_sort([23, 4, -8, 15, 4, 42]) == [-8, 4, 4, 15, 23, 42]
```

## Common mistakes
* A gap sequence that does not end in 1: the result is not fully sorted.
* Comparing `a[j]` with `a[j - 1]` inside the gapped pass instead of `a[j - gap]`.
* Expecting stability: long jumps carry elements past equal ones.

## How to run
Run the demo in `main()` at the end of `shell_sort.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.sorting.shellsort.shell_sort
```

## Related lessons
[insertionsort](../insertionsort/README.md) (the gap-1 pass), [timsort](../timsort/README.md).
