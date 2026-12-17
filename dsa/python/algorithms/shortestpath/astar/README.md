# A* search (grid)

## What it is
Shortest path between **one start and one goal**, guided by a heuristic
estimate of the remaining distance. Here on a 4-neighbour grid with unit moves.

```python
astar_grid(grid: Sequence[str], start: Sequence[int], goal: Sequence[int]) -> int
```

`grid` is a list of equal-length strings (`'.'` open, `'#'` wall); `start` and
`goal` are `[row, col]`. Returns the number of moves on a shortest path, `0`
when `start == goal`, and `-1` if there is no path (including a start or goal
on a wall). Raises `IndexError` for a cell outside the grid and `ValueError`
for an empty, ragged or invalid grid.

## How it works
1. `g(cell)` = moves so far; `h(cell)` = Manhattan distance to the goal;
   `f = g + h` estimates the length of the best path through `cell`.
2. A min-heap ordered by `(f, h, counter)` starts with the start cell.
3. Pop the smallest `f`. Skip it if a shorter `g` for that cell was recorded
   later (stale entry). If it is the goal, return its `g`.
4. Try up, down, left, right: an open neighbour whose `g + 1` beats its best
   known `g` is recorded and pushed.

Why stopping at the first pop of the goal is correct: Manhattan distance never
overestimates on a 4-neighbour unit grid (**admissible**) and changes by at most
1 per move (**consistent**), so `f` never decreases along a path and the goal
is popped with its optimal `g`. With `h = 0` A* is exactly Dijkstra; a good `h`
just expands fewer cells.

## Complexity
| Time | Space |
|---|---|
| O(RC log(RC)) worst case for an R×C grid | O(RC) |

## When to use it
* Path finding in games, robots and maps, where there is one target and a good distance estimate.
* Many targets or no useful heuristic: BFS (unit weights) or Dijkstra.

## Usage
```python
from algorithms.shortestpath.astar import astar_grid

grid = ["....",
        "###.",
        "...."]
assert astar_grid(grid, [0, 0], [2, 0]) == 8
assert astar_grid([".#."], [0, 0], [0, 2]) == -1
```

## Common mistakes
* An inadmissible heuristic (e.g. Manhattan × 2): the first path found may not be shortest.
* Marking a cell closed when it is **pushed**: a later, cheaper route to it is ignored.
* Mixing up `(row, col)` and `(x, y)`.
* Treating a wall start/goal as an error instead of "no path".

## How to run
Run the demo in `main()` at the end of `astar.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.shortestpath.astar.astar
```

## Related lessons
[dijkstra](../dijkstra/README.md), [bfs](../../graphtraversal/bfs/README.md).
