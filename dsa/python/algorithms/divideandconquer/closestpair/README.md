# Closest pair of points

## What it is
Given at least two points with integer coordinates, find the smallest distance between
any two of them. The function returns the **squared** distance, an exact integer
(no square root, no floats). Duplicate points give 0.

```python
closest_pair(points: Sequence[Sequence[int]]) -> int
```

Raises `ValueError` for fewer than 2 points.

## How it works
1. Sort the points by `x` (then `y`) once.
2. Split at the middle point `mid_x`; solve each half recursively. Let `best` be the
   smaller of the two answers.
3. Only a pair that **straddles** the split could beat `best`, and both of its points lie
   within `sqrt(best)` of the line: the strip of points with `(x - mid_x)² < best`.
4. Walk the strip in order of `y`, comparing each point with the next ones while
   `(dy)² < best`. Inside a `2d × d` box at most 8 points can be pairwise `>= d` apart,
   so each point checks at most 7 followers: O(n) per level.
5. Each call also returns its points sorted by `y`, built by merging its halves (as in
   merge sort), so the strip never needs its own sort.
6. Three or fewer points: brute force.

## Complexity
O(n log n) time (one sort, then T(n) = 2T(n/2) + O(n)), O(n) space,
O(log n) recursion depth. Brute force over all pairs is O(n²). Re-sorting the strip at
every level instead of merging gives O(n log² n), still fine in practice.

## When to use it
* Collision checks, clustering seeds, nearest neighbours in 2-D.
* For many nearest-neighbour queries build a k-d tree or a grid instead.
* With floats, compare squared distances to avoid square roots and rounding.

## Usage
```python
from algorithms.divideandconquer.closestpair import closest_pair

assert closest_pair([[0, 0], [3, 4]]) == 25
assert closest_pair([[0, 0], [10, 10], [1, 1], [5, 5]]) == 2
```

## Common mistakes
* Returning the root distance as a float: the contract is the exact squared integer.
* Skipping the strip: misses pairs that straddle the split.
* A strip test using `abs(dx) < best` with `best` squared (mixing units).
* Sorting the strip by `x` instead of `y` and stopping the inner loop too early.

## How to run
Run the demo in `main()` at the end of `closest_pair.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.divideandconquer.closestpair.closest_pair
```

## Related lessons
[Merge sort with inversions](../mergesort/README.md), [Strassen](../strassen/README.md).
