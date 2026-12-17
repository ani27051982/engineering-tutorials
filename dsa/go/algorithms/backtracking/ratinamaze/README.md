# Rat in a maze (Go)

Package `tutorials/dsa/algorithms/backtracking/ratinamaze`, file `rat_in_maze.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/backtracking/ratinamaze/demo
```

## What it is

A grid of 0 (wall) and 1 (open). List every path from the top-left cell to
the bottom-right cell that moves up, down, left or right through open cells
and never visits a cell twice. Paths are strings of `D`, `L`, `R`, `U`.

## How it works

1. Validate: non-empty, rectangular, only 0/1. A blocked start or end gives
   `[]`.
2. `walk(r, c)`: at the target, record the path. Otherwise mark `(r, c)`
   as visited.
3. Try `D`, `L`, `R`, `U` in that order; for each in-bounds, open, unvisited
   neighbour: push the letter, recurse, pop it.
4. **Unmark** `(r, c)` before returning, so other paths can use it.
5. Sort the paths (the D, L, R, U order already produces them sorted).

## Complexity

| | Time | Space |
|---|---|---|
| `RatInMaze` | O(4^(rows*cols)) worst case | O(rows*cols) |

The number of simple paths itself can be exponential; an open 3x3 grid
already has 12.

## When to use it

Enumerating *all* routes, small puzzles, or as the base for constrained path
searches. To find *one* path or the shortest one, use
[BFS](../../graphtraversal/bfs/README.md) instead.

## API

```go
func RatInMaze(grid [][]int) ([]string, error) // ErrEmptyGrid, ErrRaggedGrid, ErrBadCell
func Render(grid [][]int, path string) string   // debugging picture
```

## Usage

```go
paths, _ := ratinamaze.RatInMaze([][]int{{1, 1}, {1, 1}}) // [DR RD]
```

## Common mistakes

* **Only allowing D and R**: misses paths that must go up or left.
* **Forgetting to unmark** a cell: later branches think it is still used
  and paths go missing.
* **Treating a 1x1 open grid as "no path"**: it has one empty path.

## Related lessons

* [N-queens](../nqueens/README.md), [DFS](../../graphtraversal/dfs/README.md)
