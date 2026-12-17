# Rat in a maze

## What it is
A rat starts at the top-left cell of a grid and wants the bottom-right cell. Cells with
`1` are open, `0` are walls. List **every simple path** (no cell visited twice) as a
string of moves `D` (down), `L` (left), `R` (right), `U` (up).

```python
rat_in_maze(grid: Sequence[Sequence[int]]) -> list[str]   # sorted
```

A blocked start or end gives `[]`; a 1×1 open grid gives `[""]`. Raises `ValueError` for
an empty grid or first row, ragged rows, or a value other than 0/1. Grids may be rectangular.

## How it works
1. If start or end is a wall, return `[]`.
2. `walk(r, c)`: if this is the target, record the moves so far.
   Otherwise mark `(r, c)` visited and try `D, L, R, U` in that order; for each move to an
   in-bounds, open, unvisited cell, append the letter, recurse, pop it.
3. **Unmark** `(r, c)` before returning, so other paths may use the cell.
4. Return the paths sorted (D, L, R, U is alphabetical, so they already are).

The open 3×3 grid has 12 paths, e.g. `DDRR`, `DDRURD`, `RRDLLDRR`.

## Complexity
Exponential: O(4^(rows·cols)) in the worst case, because the number of simple paths
explodes on open grids. O(rows·cols) space for the marks and the recursion.

## When to use it
* When you need *all* paths (or paths with extra constraints) on small grids.
* For one path or the shortest path, use [BFS](../../graphtraversal/bfs/README.md):
  O(rows·cols).
* Counting paths on large open grids needs DP or is #P-hard in general; do not enumerate.

## Usage
```python
from algorithms.backtracking.ratinamaze import rat_in_maze

grid = [[1, 0, 0, 0], [1, 1, 0, 1], [1, 1, 0, 0], [0, 1, 1, 1]]
assert rat_in_maze(grid) == ["DDRDRR", "DRDDRR"]
assert rat_in_maze([[1]]) == [""]
```

## Common mistakes
* Only allowing `D` and `R`: misses paths that must go up or left around walls.
* Forgetting to unmark a cell on the way back: later paths through it are lost
  (the open 3×3 then yields fewer than 12).
* Marking the target cell and stopping other paths from reaching it.

## How to run
Run the demo in `main()` at the end of `rat_in_maze.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.backtracking.ratinamaze.rat_in_maze
```

## Related lessons
[N-queens](../nqueens/README.md), [BFS](../../graphtraversal/bfs/README.md),
[DFS](../../graphtraversal/dfs/README.md).
