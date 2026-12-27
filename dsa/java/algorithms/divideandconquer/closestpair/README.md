# Closest pair of points (`ClosestPair`)

Given at least two points with integer coordinates, return the **squared** distance between
the two closest ones (exact integer arithmetic; take the square root yourself if you need it).
Duplicate points give 0.

## How it works
1. Sort the points by x (then y).
2. **Divide** at the middle point and remember its x (`midX`).
3. **Conquer**: solve each half; `best` = the smaller of the two answers. Up to three points
   are solved by checking every pair.
4. **Combine**: a closer pair would have to straddle the split, so both points lie within
   `sqrt(best)` of the line `x = midX`: keep the strip of points with `(x - midX)² < best`.
5. Walk the strip in y order and compare each point with the next ones only while
   `(dy)² < best`. A packing argument shows only a constant number (≤ 7) can qualify, so the
   strip costs O(n).
6. Each call also returns its points sorted by y by merging its halves (as in merge sort), so the
   strip is in y order without sorting at every level.

## Complexity
| Time | Space |
|---|---|
| O(n log n) (T(n) = 2T(n/2) + O(n)) | O(n) |

Sorting the strip at every level instead of merging gives O(n log² n), still far better than
the O(n²) brute force.

The squared distance is a `long`: exact while every |coordinate| is below 2³⁰. Larger coordinates
can overflow it.

## When to use it
- Collision checks, clustering seeds, nearest facilities among many points in 2-D.
- For repeated nearest-neighbour queries build a k-d tree or a grid instead; in high dimensions
  use approximate methods.

## Usage
```java
import algorithms.divideandconquer.closestpair.ClosestPair;

ClosestPair.closestPair(new int[][] {{0, 0}, {3, 4}});                                // 25
ClosestPair.closestPair(new int[][] {{2, 3}, {12, 30}, {40, 50}, {5, 1}, {12, 10}, {3, 4}}); // 2
```
Fewer than two points throws `IllegalArgumentException`.

## Common mistakes
- Returning the root distance as a float (and losing exactness) when the squared value is asked for.
- Ignoring pairs that straddle the split (the `pair straddles the split` case).
- Using `<=` for the strip or the `dy` cut-off with distances instead of squared distances,
  mixing up units.
- Reading `midX` after the recursion has re-ordered the points.

## How to run
`ClosestPair` has a `main` that demonstrates this lesson and prints each step. From the repository
root:
```bash
cd dsa/java
make run CLASS=algorithms.divideandconquer.closestpair.ClosestPair
# or, without make:
mvn -q compile && java -cp target/classes algorithms.divideandconquer.closestpair.ClosestPair
```

## Related lessons
- [mergesort](../mergesort/README.md): the merge-by-y step is its merge.
- [sorting](../../sorting/README.md): the initial sort by x.
