# Closest pair of points

Given points in the plane, find the two closest ones. Comparing every pair is O(n^2); divide
and conquer does it in O(n log n).

File: [`closest-pair.js`](closest-pair.js) · API: `closestPair(points)` → the **squared** distance

The lesson returns the squared distance so integer inputs give an exact integer answer
(`[[0, 0], [3, 4]]` → 25, not 5.0).

## How it works
1. Sort the points by x (ties by y).
2. Split them at the middle index into a left and a right half; solve each recursively.
   With at most 3 points, just compare every pair.
3. Let `best` be the smaller of the two answers. A better pair must have one point on each side,
   so both lie in the **strip** of points whose horizontal distance to the split line is less
   than `sqrt(best)`, i.e. `(x - midX)^2 < best`.
4. Walk the strip in y order. For each point compare it with the following points only while
   their vertical gap is still small (`dy^2 < best`). Geometry guarantees only a constant number
   (at most 7) of such followers, so the strip costs O(n).
5. Each call returns its points sorted by y by merging its halves, so no re-sorting is needed.

## Complexity
| | time | space |
|---|---|---|
| divide and conquer | O(n log n) | O(n) |
| brute force | O(n^2) | O(1) |

The squared distance is a JavaScript number: exact for integer coordinates while every
|coordinate| is at most 2^25 (the result then stays within 2^53). Beyond that it can be rounded.

## When to use it
- Collision detection, clustering seeds, nearest facilities, any "which two are nearest" question
  on a static set of points.
- For many nearest-neighbour *queries*, build a k-d tree or a grid instead.

## Usage
```js
import { closestPair } from './closest-pair.js';

closestPair([[0, 0], [3, 4]]);                    // 25
closestPair([[0, 0], [10, 10], [1, 1], [11, 9]]); // 2
closestPair([[5, 5], [5, 5]]);                    // 0 (duplicates)
closestPair([[1, 2]]);                            // throws RangeError
```

## Common mistakes
- Forgetting pairs that straddle the split line (only comparing within each half).
- Comparing every strip point with every other strip point: O(n^2) again.
- Using `sqrt` and floats, then comparing distances with `===`.
- Re-sorting the strip by y in every call: correct, but O(n log^2 n).

## How to run
`closest-pair.js` ends with a small `main()` demo that prints each step. It runs only when
the file is executed directly; importing it (as the tests and `index.js` do) prints nothing.

```bash
cd dsa/nodejs
node algorithms/divideandconquer/closestpair/closest-pair.js
```

## Related lessons
[mergesort (inversions)](../mergesort/README.md) (the same merge step),
[strassen](../strassen/README.md).
