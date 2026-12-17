# Rat in a maze (`RatInAMaze`)

Lists every **simple path** (no cell visited twice) from the top-left to the bottom-right cell
of a 0/1 grid, moving Down, Left, Right or Up through open cells (`1`). Paths are strings of
`D`, `L`, `R`, `U`, returned sorted. The grid may be rectangular.

## How it works
1. Validate: non-empty grid and first row, all rows the same length, cells only 0 or 1.
2. If the start or the end is blocked, return `[]`. A 1x1 open grid returns `[""]`.
3. Depth-first search from `(0, 0)`: mark the cell, then try D, L, R, U in that order into
   cells that are inside the grid, open and not marked, appending the move letter.
4. On reaching the bottom-right cell record the path.
5. **Unmark** the cell when leaving it, so other paths may still use it.
6. Sort the result (D < L < R < U alphabetically, so it is already sorted; sorting makes the
   contract independent of the move order).

## Complexity
| Time | Space |
|---|---|
| O(4^(rows·cols)) worst case (all simple paths of an open grid) | O(rows · cols) |

An open 3x3 grid already has 12 paths; the count grows explosively with the grid size.

## When to use it
- Teaching "visit, recurse, unvisit": enumerating all paths, word search on a letter grid,
  Hamiltonian-path style puzzles.
- To find just **one** path or the **shortest** path, use
  [bfs](../../graphtraversal/bfs/README.md) (O(rows · cols)) instead.

## Usage
```java
import algorithms.backtracking.ratinamaze.RatInAMaze;

int[][] maze = {{1, 0, 0, 0}, {1, 1, 0, 1}, {1, 1, 0, 0}, {0, 1, 1, 1}};
RatInAMaze.ratInMaze(maze); // [DDRDRR, DRDDRR]
```
An empty grid, ragged rows or a value other than 0/1 throws `IllegalArgumentException`.

## Common mistakes
- Allowing only D and R moves (misses paths that must go up or left).
- Forgetting to unmark a cell, which silently loses paths (the open 3x3 grid has 12).
- Marking a cell visited globally like BFS does: correct for reachability, wrong for "all paths".

## How to run
`RatInAMaze` has a `main` that demonstrates this lesson and prints each step. From the repository
root:
```bash
cd dsa/java
make run CLASS=algorithms.backtracking.ratinamaze.RatInAMaze
# or, without make:
mvn -q compile && java -cp target/classes algorithms.backtracking.ratinamaze.RatInAMaze
```

## Related lessons
- [bfs](../../graphtraversal/bfs/README.md) / [dfs](../../graphtraversal/dfs/README.md): reachability
  and shortest paths on the same grid.
- [nqueens](../nqueens/README.md): the same mark / recurse / unmark pattern.
