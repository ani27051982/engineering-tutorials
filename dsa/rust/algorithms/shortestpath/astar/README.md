# A* search on a grid (Rust)

`astar_grid` in [`mod.rs`](mod.rs); errors in [`../error.rs`](../error.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `shortestpath_astar`.

```bash
cd dsa/rust
cargo run --example shortestpath_astar    # or: make run EXAMPLE=shortestpath_astar
```

## What it is

Dijkstra expands vertices in order of distance from the start, in every direction. A* orders the
frontier by `f = g + h`: the cost so far `g` plus a **heuristic** estimate `h` of the cost still to
go. If `h` never overestimates (admissible) and never drops by more than one step's cost per step
(consistent), the first time the goal is popped its cost is optimal, and usually far fewer cells
are expanded. Here the map is a text grid with 4-way moves of cost 1, and `h` is the Manhattan
distance to the goal, which is both admissible and consistent for such moves.

## How it works

1. Validate: non-empty grid, equal-length rows, only `.` (open) and `#` (wall), start and goal
   inside the grid. A start or goal **on a wall** simply has no path (`Ok(None)`).
2. `best[start] = 0`; push `(f, h, counter, start)` on a min-heap (`BinaryHeap` of `Reverse`).
   Smaller `f` first, then the cell closer to the goal, then first-come (the insertion counter).
3. Pop the smallest. If it is the goal, return its `g = f − h`. If a cheaper `g` for that cell was
   found after this entry was pushed, the entry is stale: skip it.
4. Expand up, down, left, right (in that order). For each open in-grid neighbour, if `g + 1`
   beats its `best`, record it and push it with `f = g + 1 + h(neighbour)`.
5. Heap empty: no path.

## Complexity

| | |
|---|---|
| Time | O(RC log RC) for an R × C grid in the worst case (it degrades to Dijkstra), usually much less |
| Extra space | O(RC) for `best` and the heap |

## When to use it

Path finding with a good estimate of the remaining distance: game maps, robot navigation, puzzle
solvers (with a problem-specific heuristic). With `h = 0` it is Dijkstra; with unit weights and
no heuristic, plain BFS is simpler.

## Usage

```rust
use dsa::algorithms::shortestpath::astar::astar_grid;

let grid = ["....", ".##.", ".#..", "...."];
assert_eq!(astar_grid(&grid, (0, 0), (2, 2))?, Some(6));
assert_eq!(astar_grid(&[".#.", ".#.", ".#."], (0, 0), (0, 2))?, None);
assert!(astar_grid(&["..", ".."], (2, 0), (0, 0)).is_err()); // start outside the grid
```

The fixtures write "no path" as `-1`; here it is `None`. Errors are
`ShortestPathError::Input(DsaError::Empty | LengthMismatch | IndexOutOfBounds)` and
`ShortestPathError::InvalidCell { row, col, found }`.

## Common mistakes

* An inadmissible heuristic (e.g. Euclidean distance × 2): faster, but no longer optimal.
* Closing a cell when it is *pushed* instead of when it is *popped*, or never re-opening it when a
  cheaper route appears: a heuristic pointing into a dead end then yields a longer path (named bug
  `astar_heuristic_into_a_dead_end_still_finds_the_optimum`).
* Off-grid moves: here `checked_add_signed` turns "row −1" into `None` instead of an underflow.
* Returning the cost when the goal is *pushed* rather than popped.

## Related lessons

[dijkstra](../dijkstra/README.md) (A* with `h = 0`), [bfs](../../graphtraversal/bfs/README.md)
(unit weights without a heuristic).
