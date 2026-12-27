# Closest pair of points (Go)

Package `tutorials/dsa/algorithms/divideandconquer/closestpair`, file `closest_pair.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/divideandconquer/closestpair/demo
```

## What it is

Given at least two points with integer coordinates, the smallest distance
between any two of them. The function returns the **squared** distance,
which is an exact integer and ranks pairs the same way as the real one.

## How it works

1. Sort the points by x (then y).
2. **Divide** at the middle point, `midX = pts[mid].x`.
3. **Conquer**: closest pair in each half; `best` = the smaller answer.
   Three or fewer points: brute force.
4. **Combine**: a better pair must cross the line, with both points in the
   strip `(x - midX)^2 < best`. Sort the strip by y and compare each point
   with the next ones only while `(dy)^2 < best`; geometry limits this to at
   most 7 neighbours, so the strip scan is linear.

## Complexity

| | Time | Space |
|---|---|---|
| brute force | O(n^2) | O(1) |
| this code (strip sorted in every call) | O(n log^2 n) | O(n) |
| with the y-order merged during the recursion | O(n log n) | O(n) |

The squared distance is an `int` (64 bits): exact while every |coordinate| is below 2^30. Larger
coordinates can overflow it.

## When to use it

Collision detection, clustering seeds, nearest facilities, when n is large
enough that O(n^2) hurts. For many queries against fixed points, build a
k-d tree instead; for small n the brute force is simpler and fast.

## API

```go
type Point = [2]int
func ClosestPair(points []Point) (int, error) // squared distance; ErrTooFewPoints
```

## Usage

```go
d2, _ := closestpair.ClosestPair([]closestpair.Point{{0, 0}, {3, 4}}) // 25
```

## Common mistakes

* **Returning the root distance as a float**: inexact and needlessly slow;
  compare squared integers.
* **Ignoring pairs that straddle the split**: halves `{0, 10, 20}` and
  `{21, 31, 41}` on a line each report 100, the answer is 1.
* **Comparing every strip point with every other**: quadratic again; stop
  as soon as `dy^2 >= best`.

## Related lessons

* [Merge sort / inversions](../mergesort/README.md), [Strassen](../strassen/README.md)
