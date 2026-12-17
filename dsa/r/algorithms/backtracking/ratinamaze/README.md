# Rat in a maze (R)

File: [`rat_in_maze.R`](rat_in_maze.R) · function `rat_in_maze(grid)`

## What it is
Every **simple path** (no cell twice) from the top-left to the bottom-right
cell of a 0/1 grid, moving one step Down, Left, Right or Up through open
cells (1). Each path is a string of moves such as `"DDRDRR"`.

## How it works
1. If the start or the end cell is blocked, there is no path.
2. `go(r, c)`: at the target, record the move string. Otherwise mark the
   cell as seen and try `D, L, R, U` in that order into cells that are
   inside the grid, open, and not seen.
3. After trying all moves, **unmark** the cell so other paths can use it.
4. D < L < R < U alphabetically, so the paths come out sorted (sorted again
   to make it explicit).

## Complexity
| | Time | Space |
|---|---|---|
| `rat_in_maze` | O(4^(rows·cols)) worst case | O(rows·cols) |

## When to use it
Enumerating routes in small grids and puzzles; the pattern for any
"all paths" search where cells may not repeat.

## When not to
For a *shortest* path use BFS; for "is there a path" use BFS/DFS with a
permanent visited set. Counting paths in big open grids needs DP, not
enumeration.

## API
`rat_in_maze(grid)`: sorted character vector of move strings;
`character(0)` when the start or end is blocked or nothing connects them,
`""` for a 1×1 open grid. `grid` is a matrix or a list of rows (rectangles
allowed). `tutorial_value_error` for an empty grid, ragged rows or a value
other than 0/1.

## Usage
```r
source("load_all.R")
rat_in_maze(list(c(1, 0, 0, 0), c(1, 1, 0, 1), c(1, 1, 0, 0), c(0, 1, 1, 1)))
# "DDRDRR" "DRDDRR"
length(rat_in_maze(matrix(1, 3, 3)))   # 12
```

## Common mistakes
* Allowing only D and R: winding mazes need U and L.
* Forgetting to unmark a cell: later paths through it are lost (an open
  3×3 grid has 12 paths).
* Marking the target cell before checking for it.

## How to run
[`rat_in_maze.R`](rat_in_maze.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/backtracking/ratinamaze/rat_in_maze.R
```

## Related lessons
* [bfs](../../graphtraversal/bfs/README.md) and [dfs](../../graphtraversal/dfs/README.md): reachability and shortest paths on grids.
* [sudokusolver](../sudokusolver/README.md): mark / recurse / undo.
