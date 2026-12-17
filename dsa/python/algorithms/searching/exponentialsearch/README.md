# Exponential search

## What it is
Find a range that must contain the target by **doubling** a bound (1, 2, 4,
8, ...), then binary-search inside it. Also called galloping search; Timsort uses
the same idea. Returns the **leftmost** index, or `-1`.

```python
exponential_search(items: Sequence[C], target: C) -> int   # C: anything ordered with <
```

## How it works
1. Empty list → `-1`. `bound = 1`.
2. While `bound < n` and `items[bound] < target`: `bound *= 2`.
3. Lower bound (first index with `items[i] >= target`) over `[bound // 2, min(bound, n - 1) + 1)`.
4. Return that index if it holds the target, else `-1`.

The loop last passed over `bound // 2`, so everything up to there is smaller
than the target; and it stopped at `bound`, so the leftmost copy cannot lie
beyond `min(bound, n - 1)`.

## Complexity
| Time | Extra space |
|---|---|
| O(log i), `i` = position of the answer | O(1) |

## When to use it
* The target is likely near the **front** of a long sorted list.
* **Unbounded** or streamed sorted data where `n` is unknown: keep doubling until you pass the target.
* Merging sorted runs (galloping mode in Timsort).

## Usage
```python
from algorithms.searching.exponentialsearch import exponential_search

assert exponential_search(list(range(17)), 16) == 16
assert exponential_search([1, 2, 2, 2, 9], 2) == 1
```

## Common mistakes
* Starting at `bound = 0`: `0 * 2` never grows.
* Never checking index 0 (searching from `bound` instead of `bound // 2`).
* Searching `[bound // 2, bound)` and missing the target at index `bound`, or
  reading `items[bound]` past the end: clamp to `n - 1`.

## How to run
Run the demo in `main()` at the end of `exponential_search.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.searching.exponentialsearch.exponential_search
```

## Related lessons
[binarysearch](../binarysearch/README.md), [jumpsearch](../jumpsearch/README.md), [timsort](../../sorting/timsort/README.md).
