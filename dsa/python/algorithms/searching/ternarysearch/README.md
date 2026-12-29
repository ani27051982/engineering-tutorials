# Ternary search

## What it is
Find the **peak** (maximum) of a strictly unimodal list (strictly up, then
strictly down) by comparing two interior points and discarding a third of the
range each step. The same idea minimises or maximises unimodal functions.

```python
ternary_search(items: Sequence[C]) -> int   # index of the maximum; ValueError on []
```

## How it works
1. `lo = 0, hi = n - 1`. While more than 3 elements remain (`hi - lo > 2`):
2. `m1 = lo + (hi - lo) // 3`, `m2 = hi - (hi - lo) // 3`.
3. `items[m1] < items[m2]`: `m1` is on the rising slope, the peak is to its
   right: `lo = m1 + 1`. Otherwise `m2` is on the falling slope (or both equal,
   which with strict slopes puts the peak strictly between them): `hi = m2 - 1`.
4. Scan the last ≤ 3 elements and return the first index of the largest.

## Complexity
| Time | Extra space |
|---|---|
| O(log n) (each step keeps 2/3 of the range) | O(1) |

For a sorted-array lookup binary search needs fewer comparisons; ternary search
is for **unimodal** data where "which side is the target on?" is answered by
comparing two points of the sequence.

## When to use it
* A list or function that rises then falls (peak finding, optimising a convex/concave cost).
* For discrete arrays, binary search on the slope (`a[mid] < a[mid + 1]`) is an equally good alternative.

## Usage
```python
from algorithms.searching.ternarysearch import ternary_search

assert ternary_search([1, 4, 9, 16, 12, 8, 3]) == 3
assert ternary_search([1, 2, 3]) == 2   # strictly increasing counts as unimodal
```

## Common mistakes
* Plateaus (equal neighbours): the comparison cannot tell the sides apart and
  the answer may be wrong, e.g. `[0, 0, 0, 0, 0, 0, 0, 9, 0]` returns 0. The
  precondition is **strict** unimodality.
* Looping while `lo < hi` with `lo = m1` / `hi = m2` (without `+ 1` / `- 1`): on 2 or 3
  elements `m1 == lo`, `m2 == hi` and the loop never ends.
* Forgetting the empty-list case (there is no maximum).

## How to run
Run the demo in `main()` at the end of `ternary_search.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.searching.ternarysearch.ternary_search
```

## Related lessons
[binarysearch](../binarysearch/README.md), [binarysearchonanswer](../binarysearchonanswer/README.md).
