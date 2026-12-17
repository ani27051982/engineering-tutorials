# Interpolation search

## What it is
Binary search that **guesses** where the target is from its value, the way you
open a phone book near the end for "Williams". On uniformly spread integers it
needs only O(log log n) probes. Returns the **leftmost** index, or `-1`.

```python
interpolation_search(items: Sequence[int], target: int) -> int
```

## How it works
1. `lo = 0, hi = n - 1`. Loop while `lo <= hi` and `items[lo] <= target <= items[hi]`
   (outside that window the target cannot be present).
2. Probe `pos = lo + (target - items[lo]) * (hi - lo) // (items[hi] - items[lo])`.
   If `items[lo] == items[hi]`, the whole window equals the target: probe `lo`
   (and avoid dividing by zero).
3. Hit: step left while `items[pos - 1] == target`, return `pos` (leftmost copy).
4. `items[pos] < target` → `lo = pos + 1`, else `hi = pos - 1`.

The numerator is ≥ 0 and the denominator > 0, so Python's floor division gives
the same probe as truncating division in Java, Go or C.

## Complexity
| Uniform data | Worst (skewed, e.g. powers of two) | Extra space |
|---|---|---|
| O(log log n) expected | O(n) | O(1) |

Stepping left over duplicates adds O(number of copies).

## When to use it
* Large sorted arrays of numbers that are spread roughly evenly (IDs, timestamps).
* Not for skewed data, strings or tiny arrays: binary search is safer.

## Usage
```python
from algorithms.searching.interpolationsearch import interpolation_search

assert interpolation_search(list(range(0, 300, 3)), 150) == 50
assert interpolation_search([7, 7, 7, 7], 7) == 0
```

## Common mistakes
* Dividing by `items[hi] - items[lo]` when it is 0 (all-equal window): crash.
* Probing without the `items[lo] <= target <= items[hi]` check: `pos` leaves the array.
* Computing the product in 32-bit integers in other languages: overflow.
* Returning the first hit instead of the leftmost copy.

## How to run
Run the demo in `main()` at the end of `interpolation_search.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.searching.interpolationsearch.interpolation_search
```

## Related lessons
[binarysearch](../binarysearch/README.md), [jumpsearch](../jumpsearch/README.md).
