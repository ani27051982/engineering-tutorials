# Quick sort

## What it is
Pick a pivot, partition the list into "less than", "equal to" and "greater than"
the pivot, then sort the outer parts. Returns a **new** list.

```python
quick_sort(items: Sequence[C]) -> list[C]   # C: anything ordered with <
```

## How it works
1. Copy the input; sort the range `[lo, hi]` of the copy in place.
2. **Pivot**: the median of `a[lo]`, `a[mid]` and `a[hi]` (median-of-three), so
   already sorted or reversed input no longer picks the worst pivot.
3. **Three-way partition** (Dutch national flag) with pointers `lt`, `i`, `gt`:
   smaller values are swapped to the front, larger ones to the back, equal ones
   stay in the middle. Afterwards `a[lo:lt] < pivot`, `a[lt:gt+1] == pivot`,
   `a[gt+1:hi+1] > pivot`.
4. **Recurse into the smaller side only** and loop on the larger side. Each
   recursive call handles at most half the range, so the stack depth is O(log n).

## Complexity
| Best | Average | Worst | Stack | Stable |
|---|---|---|---|---|
| O(n) (all equal) | O(n log n) | O(n²) (very unlikely) | O(log n) | no |

## When to use it
* Sorting arrays in memory where stability does not matter: usually the fastest comparison sort in practice.
* Not when you need a worst-case guarantee (use merge sort or heap sort) or stability.

## Usage
```python
from algorithms.sorting.quicksort import quick_sort

assert quick_sort([3, 6, 1, 6, 0]) == [0, 1, 3, 6, 6]
assert quick_sort(list(range(10_000))) == list(range(10_000))  # sorted input is fine
```

## Common mistakes
* First- or last-element pivot: O(n²) and a `RecursionError` on sorted input (named regression test).
* Two-way partition on many equal keys: O(n²) again (named regression test).
* Recursing into both sides: the stack can grow to O(n) in the worst case.
* Advancing `i` after swapping with `gt`: the swapped-in element has not been examined yet.

## How to run
Run the demo in `main()` at the end of `quick_sort.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.sorting.quicksort.quick_sort
```
