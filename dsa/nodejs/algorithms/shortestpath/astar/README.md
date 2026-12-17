# A* search (grid)

Dijkstra explores in every direction equally. A* adds a **heuristic** estimate
of the remaining distance, so it expands the cells that look closest to the
goal first, and still returns an optimal path if the estimate never overshoots.

File: [`astar.js`](astar.js) · API: `astarGrid(grid, start, goal)` → number of moves, or -1

## How it works
1. Grid: equal-length strings of `.` (open) and `#` (wall). `start`, `goal` = `[row, col]`.
   Out-of-grid start/goal, empty, ragged or unknown characters → `RangeError`.
   Start or goal on a wall → -1.
2. Every cell has `g` (best known moves from the start) and `h` = Manhattan distance to the goal.
3. Push the start with priority `f = 0 + h`. Repeatedly pop the smallest `f`:
   - skip it if its `g` is larger than the best known (a stale heap entry);
   - if it is the goal, return `g`;
   - otherwise try up, down, left, right; an open neighbour whose `g + 1` beats its best is pushed
     with `f = g + 1 + h(neighbour)`.
4. Heap empty → the goal is unreachable: -1.

Why it is optimal: Manhattan distance never overestimates on a 4-neighbour unit
grid (*admissible*) and changes by at most 1 per move (*consistent*), so when the
goal is popped no cheaper route can still be waiting in the heap.

```
. . . .
. # # .      start [0, 0], goal [2, 3]: 5 moves
. . . .
```

## Complexity
| Time | Space |
|---|---|
| O(R·C·log(R·C)) worst case; usually far fewer cells than Dijkstra | O(R·C) |

## When to use it
- Path-finding on maps, grids and games when you know where the goal is and have a good estimate.
- h = 0 turns A* into Dijkstra; an h that overestimates is faster but no longer optimal.
- Many goals or "distances to everything": BFS / Dijkstra instead.

## Usage
```js
import { astarGrid } from './astar.js';

astarGrid(['...', '...', '...'], [0, 0], [2, 2]);           // 4
astarGrid(['.#.', '.#.', '.#.'], [0, 0], [0, 2]);           // -1 (wall splits the grid)
astarGrid(['..'], [0, 0], [3, 0]);                          // throws RangeError
```

## Common mistakes
- An inadmissible heuristic (e.g. Euclidean × 2, or counting diagonals on a 4-neighbour grid):
  paths come back too long.
- Closing a cell the first time it is PUSHED instead of when it is popped with its best `g`.
- Returning when the goal is pushed rather than popped: a cheaper path may still be in the heap.
- Swapping rows and columns: `grid[row][col]`, row 0 is the first string.

## How to run
`astar.js` ends with a small `main()` demo that prints each step. It runs only when the file
is executed directly; importing it (as the tests and `index.js` do) prints nothing.

```bash
cd dsa/nodejs
node algorithms/shortestpath/astar/astar.js
```

## Related lessons
[dijkstra](../dijkstra/README.md) (A* with h = 0) · [bfs](../../graphtraversal/bfs/README.md)
(unit weights, no heuristic) · [graphutil MinHeap](../../graphutil/README.md)
