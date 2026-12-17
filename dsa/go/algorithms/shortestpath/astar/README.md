# A* search on a grid (Go)

Package `tutorials/dsa/algorithms/shortestpath/astar`, file `astar.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/shortestpath/astar/demo
```

## What it is

A* finds a shortest path from a start to **one** goal. It is Dijkstra plus a
*heuristic*: an estimate `h` of the remaining distance that pulls the search
towards the goal, so it usually explores far fewer cells. This lesson works
on a grid of strings: `'.'` open, `'#'` wall, moves up/down/left/right at cost
1, and `h` = Manhattan distance to the goal. It returns the number of moves,
or `-1` when there is no path.

## How it works

1. Validate the grid (non-empty, rectangular, only `.`/`#`) and that start and
   goal are inside it. A start or goal on a wall: return `-1`.
2. Push the start with `g = 0`, `f = g + h`.
3. Pop the entry with the smallest `f` (ties: smaller `h`, then insertion
   order). Skip it if its `g` is worse than the best known for its cell
   (stale entry).
4. If it is the goal, return `g`.
5. For each open neighbour in the order up, down, left, right: if
   `g + 1` beats its best known cost, record it and push it with
   `f = g + 1 + h(neighbour)`.
6. Heap empty: `-1`.

**Why stopping at the first pop of the goal is correct.** Manhattan distance
never overestimates (admissible) and changes by at most 1 per move
(consistent), so `f` never decreases along a path, and the first time the goal
leaves the queue no cheaper route to it can still be waiting.

## Complexity

| | Cost |
|---|---|
| Time | O(RC log(RC)) worst case for an R x C grid; often much less |
| Space | O(RC) |

## When to use it

* Path finding in games, robotics, maps: one start, one goal, and a good
  admissible estimate (straight-line or Manhattan distance).
* With `h = 0` it is exactly Dijkstra. For unit costs without a useful
  heuristic, plain BFS is simpler.
* Many goals, or distances to every vertex: Dijkstra.

## API

```go
var ErrEmptyGrid, ErrRaggedGrid, ErrBadCell, ErrOutOfBounds error
const Open, Wall = '.', '#'
func AStarGrid(grid []string, start, goal [2]int) (int, error) // moves, or -1
```

## Usage

```go
floor := []string{"....", ".##.", ".#..", "...."}
astar.AStarGrid(floor, [2]int{0, 0}, [2]int{2, 2}) // 6, nil
```

## Common mistakes

* **An inadmissible heuristic** (one that can overestimate, such as
  `2 * Manhattan`): A* returns a path, but not always the shortest.
* **Closing a cell when it is pushed** instead of when it is popped with its
  best `g`: an early, worse route can lock out the better one.
* **Treating "start or goal on a wall" as an error**: it is a valid question
  whose answer is "no path".
* **Mixing up (row, col) and (x, y).**

## Related lessons

[Dijkstra](../dijkstra/README.md) (A* with `h = 0`), [BFS](../../graphtraversal/bfs/README.md).
