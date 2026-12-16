# Searching

| Function | Input | Returns | Time |
|---|---|---|---|
| `linear_search(items, x)` | any sequence | first index or `-1` | O(n) |
| `binary_search(items, x)` | sorted | **leftmost** index or `-1` | O(log n) |
| `lower_bound(items, x)` | sorted | first `i` with `items[i] >= x` (or `len`) | O(log n) |
| `search_rotated(items, x)` | sorted then rotated, distinct | index or `-1` | O(log n) |
| `integer_sqrt(n)` | `n >= 0` | `floor(sqrt(n))` | O(log n) |

All use O(1) extra space.

## Concept
Binary search keeps an interval that must contain the answer and halves it each
step. This code uses the **half-open** interval `[lo, hi)` and the invariant

> everything left of `lo` is `< target`, everything at or right of `hi` is `>= target`.

When `lo == hi` the loop stops and `lo` is the lower bound. `binary_search` is
just "lower bound, then check that the element there equals the target", which
is why it returns the **leftmost** duplicate.

Two worked variants:
* **Rotated sorted array**: at least one half of the interval is always sorted;
  check whether the target falls inside that half.
* **Binary search on the answer** (`integer_sqrt`): search over candidate answers
  using a monotone predicate (`x * x <= n`) instead of over an array.

## When to use it
* Sorted data and many lookups: binary search. Unsorted, or a single lookup: linear search (sorting costs O(n log n)).
* "Where would I insert this?": `lower_bound` (same as `bisect.bisect_left`).
* "Smallest x such that P(x)" for a monotone P: binary search on the answer.

## Usage
```python
from algorithms.searching import binary_search, integer_sqrt, lower_bound

data = [1, 2, 2, 2, 3]
assert binary_search(data, 2) == 1     # leftmost copy
assert lower_bound(data, 2.5) == 4     # insertion point
assert integer_sqrt(99) == 9
```

## Common mistakes
* Mixing interval conventions (`hi = len` with `while lo <= hi`): off-by-one or infinite loops.
* `hi = mid - 1` with a half-open interval skips the answer.
* Returning as soon as `items[mid] == target`: you get *a* copy, not the leftmost one (named regression test).
* In Java/C/C++ `(lo + hi) / 2` overflows; write `lo + (hi - lo) / 2`. (Python ints do not overflow.)
* Using floating-point `math.sqrt` for integer square roots of large numbers: precision loss.
