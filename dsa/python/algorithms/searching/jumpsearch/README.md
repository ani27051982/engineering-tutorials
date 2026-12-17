# Jump search

## What it is
Search a **sorted** list by jumping ahead in fixed blocks of `floor(sqrt(n))`
elements, then scanning the one block that can hold the target. Returns the
**leftmost** index of the target, or `-1`.

```python
jump_search(items: Sequence[C], target: C) -> int   # C: anything ordered with <
```

## How it works
1. `step = isqrt(n)` (exact integer square root; at least 1 when `n >= 1`).
2. `prev = 0, end = step`. While `end < n` and the last element of the block,
   `items[end - 1]`, is `< target`: jump, `prev = end, end += step`.
3. Scan `items[prev : min(end, n)]` from the left. The first element equal to the
   target is the answer; the first element greater than the target means it is absent.

Why leftmost: we only jump past a block whose **last** (largest) element is
smaller than the target, so no copy of the target can be in a skipped block.

## Complexity
| Time | Extra space |
|---|---|
| O(√n): at most √n jumps plus a scan of √n elements | O(1) |

Block size `m` costs about `n / m + m` steps, smallest at `m = √n`.

## When to use it
* Sorted data where jumping **backwards** is expensive (tapes, singly linked
  skip structures): jump search only moves forward and steps back at most one block.
* Otherwise binary search (O(log n)) is faster.

## Usage
```python
from algorithms.searching.jumpsearch import jump_search

assert jump_search([0, 1, 2, 3, 3, 3, 3, 3, 3, 4, 5, 6, 7, 8, 9, 10], 3) == 3
assert jump_search([1, 4, 9], 5) == -1
```

## Common mistakes
* Jumping while `items[end] < target` (the first element of the **next** block):
  with duplicates straddling a boundary you land past the leftmost copy.
* `int(math.sqrt(n))` is fine for small n but is floating point; prefer `math.isqrt`.
* Forgetting `min(end, n)` in the final scan: index error on the last, short block.

## How to run
Run the demo in `main()` at the end of `jump_search.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.searching.jumpsearch.jump_search
```

## Related lessons
[binarysearch](../binarysearch/README.md), [exponentialsearch](../exponentialsearch/README.md), [linearsearch](../linearsearch/README.md).
