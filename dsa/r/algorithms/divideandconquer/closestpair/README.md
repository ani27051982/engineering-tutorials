# Closest pair of points (R)

File: [`closest_pair.R`](closest_pair.R) · function `closest_pair(points)`

## What it is
The smallest distance between any two of `n` points in the plane, returned
as the **squared** Euclidean distance: with integer coordinates that is an
exact whole number, while a square root would round. Duplicate points give 0.

## How it works
1. Sort the points by x (then y).
2. `solve(lo, hi)`: with 3 or fewer points, compare every pair. Otherwise
   split at the middle point (`mid_x`), solve both halves, let `best` be the
   smaller answer.
3. A closer pair must straddle the split, so both points lie in the strip
   `(x - mid_x)² < best`. Walk the strip in y order and compare each point
   with the following ones while `(dy)² < best`; geometry guarantees only a
   handful of comparisons per point.
4. To get the strip in y order without re-sorting, `solve` returns its points
   sorted by y, made by merging the halves' lists (as in merge sort).

## Complexity
| | Time | Space |
|---|---|---|
| `closest_pair` | O(n log n) | O(n), recursion depth O(log n) |
| brute force | O(n²) | O(1) |

The squared distance is a double: exact for whole-number coordinates while every |coordinate| is
at most 2^25 (the result then stays within 2^53). Beyond that it can be rounded.

## When to use it
Collision detection, clustering seeds, finding near-duplicate records in two
numeric features, the classic demonstration of a non-trivial "combine" step.

## When not to
For repeated nearest-neighbour queries build a k-d tree or a grid; in high
dimensions use approximate methods. For a few hundred points brute force is
simpler and fast enough.

## API
`closest_pair(points)`: the squared distance as a double. `points` is a list
of `c(x, y)` pairs or a two-column matrix. `tutorial_value_error` for fewer
than 2 points or malformed points.

## Usage
```r
source("load_all.R")
closest_pair(list(c(2, 3), c(12, 30), c(40, 50), c(5, 1), c(12, 10), c(3, 4)))  # 2
sqrt(closest_pair(list(c(0, 0), c(3, 4))))   # 5, take the root only at the end
```

## Common mistakes
* Ignoring pairs that straddle the split line (the strip step).
* Returning `sqrt()` of the distance mid-way and comparing floats.
* Comparing the strip points with *every* other strip point (O(n²) again)
  instead of stopping when `dy² >= best`.

## How to run
[`closest_pair.R`](closest_pair.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/divideandconquer/closestpair/closest_pair.R
```

## Related lessons
* [mergesort (inversions)](../mergesort/README.md): the same merge, used for the y order.
* [strassen](../strassen/README.md): another divide and conquer with a clever combine.
