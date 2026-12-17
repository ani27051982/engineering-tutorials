# Binary search (leftmost match, lower bound, rotated array)

## What it is
Repeatedly halve an interval that must contain the answer. Requires **sorted** input.

```python
lower_bound(items: Sequence[C], target: C) -> int     # first i with items[i] >= target, or len(items)
binary_search(items: Sequence[C], target: C) -> int   # LEFTMOST index of target, or -1
search_rotated(items: Sequence[C], target: C) -> int  # index in a rotated sorted list of distinct values, or -1
```

## How it works
`lower_bound` uses the **half-open** interval `[lo, hi)` and the invariant

> everything left of `lo` is `< target`; everything at or right of `hi` is `>= target`.

1. Start with `lo = 0`, `hi = len(items)`.
2. While `lo < hi`: look at `mid = (lo + hi) // 2`. If `items[mid] < target`, the
   answer is right of `mid`: `lo = mid + 1`. Otherwise `mid` might be the answer: `hi = mid`.
3. When `lo == hi`, `lo` is the first index with `items[lo] >= target`.

`binary_search` is "lower bound, then check that the element there equals the
target", which is why it returns the **leftmost** copy of a duplicate.

`search_rotated` (e.g. `[4, 5, 6, 0, 1, 2]`): at every step at least one half of
`[lo, hi]` is sorted. If the target lies inside that sorted half, keep it;
otherwise keep the other half.

## Complexity
| Function | Time | Extra space |
|---|---|---|
| `lower_bound`, `binary_search`, `search_rotated` | O(log n) | O(1) |

## When to use it
* Many lookups in sorted data.
* "Where would I insert this?": `lower_bound` (same as `bisect.bisect_left`).
* Counting copies: `lower_bound(x + 1) - lower_bound(x)` for integers.
* In real Python code use the `bisect` module.

## Usage
```python
from algorithms.searching.binarysearch import binary_search, lower_bound, search_rotated

data = [1, 2, 2, 2, 3]
assert binary_search(data, 2) == 1     # leftmost copy
assert lower_bound(data, 2.5) == 4     # insertion point
assert search_rotated([4, 5, 6, 0, 1, 2], 1) == 4
```

## Common mistakes
* Mixing interval conventions (`hi = len` with `while lo <= hi`): off-by-one or infinite loops.
* `hi = mid - 1` with a half-open interval skips the answer.
* Returning as soon as `items[mid] == target`: you get *a* copy, not the leftmost one (named regression test).
* In Java/C/C++ `(lo + hi) / 2` overflows; write `lo + (hi - lo) / 2`. (Python ints do not overflow.)
* `search_rotated` with duplicates: `[1, 1, 1, 0, 1]` cannot tell which half is sorted, so it needs distinct values.

## How to run
Run the demo in `main()` at the end of `binary_search.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.searching.binarysearch.binary_search
```
