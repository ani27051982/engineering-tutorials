# Rat in a maze

A grid of open (1) and blocked (0) cells. Find every path from the top-left to the
bottom-right cell that moves up, down, left or right through open cells and never visits a
cell twice.

File: [`rat-in-a-maze.js`](rat-in-a-maze.js) · API: `ratInMaze(grid)` → sorted list of move strings

## How it works
1. If the start or the end is blocked there is no path: return `[]`.
2. From the current cell, mark it as visited and try the moves `D`, `L`, `R`, `U` in that order.
   A move is allowed if it stays on the grid, lands on an open cell and that cell is not marked.
3. Append the move letter, recurse, remove the letter.
4. After trying every move, **unmark** the cell, so that other paths can still go through it.
5. Reaching the bottom-right cell records the current string.

`D < L < R < U` alphabetically, so trying moves in that order produces the paths already sorted.

## Complexity
| | time | space |
|---|---|---|
| all simple paths | O(4^(rows·cols)) worst case | O(rows·cols) |

The bound is loose but real: an open 3x3 grid already has 12 paths, and the count grows
exponentially with the grid.

## When to use it
- Enumerating all routes in small grids or puzzles.
- If you only need *one* path or the *shortest* path, use [BFS](../../graphtraversal/bfs/README.md)
  (O(rows·cols)) instead.

## Usage
```js
import { ratInMaze } from './rat-in-a-maze.js';

ratInMaze([[1, 0, 0, 0], [1, 1, 0, 1], [1, 1, 0, 0], [0, 1, 1, 1]]);   // ['DDRDRR', 'DRDDRR']
ratInMaze([[1]]);                                                      // ['']
ratInMaze([[1, 1], [1]]);                                              // throws RangeError
```

## Common mistakes
- Allowing only `D` and `R`: misses every path that must go back up or left.
- Forgetting to unmark the cell on the way back: later paths through it are lost.
- Marking the cell *before* checking the target, then never unmarking it on the early return.

## How to run
`rat-in-a-maze.js` ends with a small `main()` demo that prints each step. It runs only when
the file is executed directly; importing it (as the tests and `index.js` do) prints nothing.

```bash
cd dsa/nodejs
node algorithms/backtracking/ratinamaze/rat-in-a-maze.js
```

## Related lessons
[dfs](../../graphtraversal/dfs/README.md), [bfs](../../graphtraversal/bfs/README.md),
[nqueens](../nqueens/README.md).
