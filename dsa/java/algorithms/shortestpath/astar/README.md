# A* search on a grid (`AStar`)

Shortest path between two cells of a grid with walls. A* is Dijkstra with a sense of direction:
instead of expanding cells by cost so far `g`, it expands by `f = g + h`, where the heuristic `h`
is an optimistic estimate of the remaining cost. Cells that lead away from the goal wait.

## How it works
1. Grid: rows of `'.'` (open) and `'#'` (wall), moves up, down, left, right (in that order), each
   costing 1. Heuristic `h` = Manhattan distance `|r - goalR| + |c - goalC|`.
2. Push the start with `g = 0`. Repeatedly pop the entry with the smallest `f` (ties: smaller `h`,
   then insertion order).
3. Skip stale entries (a cheaper `g` for that cell was found since). If the popped cell is the
   goal, return `g`.
4. Otherwise, for each open neighbour, if `g + 1` beats its best known `g`, record it and push it.
5. Heap empty → the goal is unreachable: `-1`.

Why the first pop of the goal is optimal: Manhattan distance is **admissible** (never
overestimates, since each move changes it by at most 1) and **consistent** (`h(a) ≤ 1 + h(b)` for
neighbours), so `f` never decreases along a path, exactly the property that makes Dijkstra
correct. With `h = 0`, A* *is* Dijkstra.

Rules: start == goal (open) → 0; start or goal on a wall → -1; start or goal outside the grid →
`IndexOutOfBoundsException`; an empty or ragged grid or another character →
`IllegalArgumentException`.

## Complexity
| Time | Space |
|---|---|
| O(RC log RC) worst case for an R × C grid (usually far fewer cells are expanded) | O(RC) |

## When to use it
- Path finding toward **one known target** with a good admissible heuristic: games, robot
  navigation, maps (straight-line distance), puzzles (Manhattan distance for the 15-puzzle).
- All distances from one source: Dijkstra or BFS. Unweighted grids with no heuristic: BFS.

## Usage
```java
import algorithms.shortestpath.astar.AStar;

String[] grid = {"....", ".##.", ".#..", "...."};
AStar.astarGrid(grid, new int[] {0, 0}, new int[] {2, 2}); // 6
```

## Common mistakes
- An **overestimating** heuristic (e.g. Manhattan distance times 2): faster, but no longer
  shortest.
- Closing a cell when it is pushed instead of when it is popped with its best `g`.
- Allowing diagonal moves with Manhattan distance (then it overestimates; use Chebyshev or octile
  distance).
- Confusing `(row, col)` with `(x, y)`.

## How to run
`AStar` has a `main` that demonstrates this lesson and prints each step. From the repository root:
```bash
cd dsa/java
make run CLASS=algorithms.shortestpath.astar.AStar
# or, without make:
mvn -q compile && java -cp target/classes algorithms.shortestpath.astar.AStar
```

## Related lessons
[dijkstra](../dijkstra/README.md), [bfs](../../graphtraversal/bfs/README.md).
