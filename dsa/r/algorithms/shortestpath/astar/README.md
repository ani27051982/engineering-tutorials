# A* search (R)

File: [`astar_grid.R`](astar_grid.R) · function `astar_grid(grid, start, goal)`

## What it is
Dijkstra's algorithm with a sense of direction. Each frontier entry is
ordered by `f = g + h`: `g` = cost so far, `h` = an estimate of the cost
still to go. With a good estimate the search heads for the goal and expands
far fewer cells. This lesson works on a grid of open (`.`) and wall (`#`)
cells with moves up, down, left and right.

## How it works
1. Start or goal on a wall: -1. Push the start with `g = 0`, `f = h(start)`.
2. Pop the entry with the smallest `f` (GraphMinHeap). If its `g` is worse
   than the best known for that cell it is stale: skip it.
3. If it is the goal, return `g`.
4. Otherwise, for each open neighbour (up, down, left, right): if
   `g + 1` beats its best known cost, record it and push it with
   `f = g + 1 + h(neighbour)`.
5. Frontier empty: -1.

Heuristic: Manhattan distance `|r - goal_r| + |c - goal_c|`. It never
overestimates (admissible) and drops by at most 1 per move (consistent), so
the first time the goal is popped its cost is optimal.

## Complexity
| Time | Extra space |
|---|---|
| O(RC log(RC)) for an R x C grid | O(RC) |

## When to use it
Path finding with a known target and a good admissible estimate: games,
robots, maps (straight-line distance). With `h = 0` it is Dijkstra; with an
overestimating `h` it is faster but may return a longer path.

## API
`astar_grid(grid, start, goal)`: number of moves, 0 when `start == goal`,
-1 when there is no path (including start or goal on a wall). `grid` is a
character vector of equal-length rows; `start`, `goal` are `c(row, col)`,
0-based. Outside the grid → `tutorial_index_error`; empty or ragged grid, or
a character other than `.`/`#` → `tutorial_value_error`.

## Usage
```r
source("load_all.R")
astar_grid(c("...", ".#.", "..."), c(0, 0), c(2, 2))   # 4
astar_grid(c(".#."), c(0, 0), c(0, 2))                 # -1
```

## Common mistakes
* An inadmissible heuristic (e.g. Manhattan distance times 2): shorter paths
  can be missed (`astar_inadmissible_heuristic_or_closed_too_early`).
* Stopping when the goal is *pushed* instead of *popped*.
* Marking a cell closed the first time it is pushed, so a cheaper route
  found later is ignored.
* Mixing up (row, col) with (x, y).

## How to run
[`astar_grid.R`](astar_grid.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/shortestpath/astar/astar_grid.R
```

## Related lessons
[dijkstra](../dijkstra/README.md), [bfs](../../graphtraversal/bfs/README.md)
(on unit-cost grids BFS gives the same lengths).
