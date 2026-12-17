# Rat in a maze (Rust)

`rat_in_maze` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `backtracking_ratinamaze`.

```bash
cd dsa/rust
cargo run --example backtracking_ratinamaze    # or: make run EXAMPLE=backtracking_ratinamaze
```

## What it is

A grid of 0s (walls) and 1s (open cells); the rat starts top-left and must reach bottom-right,
moving down, left, right or up, never visiting a cell twice. List **every** such path as a string
of moves (`D`, `L`, `R`, `U`), sorted. Grids may be rectangular.

## How it works

1. Validate: non-empty, rectangular, only 0/1. If the start or the end is blocked, there are no
   paths.
2. From the current cell, try the moves in the order D, L, R, U. Step into a neighbour that is
   inside the grid, open and not already on the current path.
3. **Mark** a cell when entering it and **unmark** it when returning, so other paths may use it.
4. Reaching the bottom-right cell records the current move string.

D, L, R, U is alphabetical, so the paths are produced in sorted order; the function sorts anyway to
guarantee the contract. An open 1×1 grid has one empty path, `[""]`.

## Complexity

| | |
|---|---|
| Time | O(4^(rows·cols)) worst case (the number of simple paths can be exponential) |
| Extra space | O(rows·cols) for the visited marks and the current path |

## When to use it

Enumerating all routes in small grids and puzzles. To find *one* path or the *shortest* path use
[BFS](../../graphtraversal/bfs/README.md) instead, which is O(rows·cols); to count paths in a grid
that only moves down/right, use DP.

## Usage

```rust
use dsa::algorithms::backtracking::ratinamaze::rat_in_maze;

let maze = vec![vec![1, 0, 0, 0], vec![1, 1, 0, 1], vec![1, 1, 0, 0], vec![0, 1, 1, 1]];
assert_eq!(rat_in_maze(&maze)?, ["DDRDRR", "DRDDRR"]);
assert!(rat_in_maze(&[vec![1, 1], vec![1]]).is_err()); // ragged
```

## Common mistakes

* Allowing only D and R moves (`rectangle needs U and L` case).
* Forgetting to unmark a cell on the way back: loses paths (an open 3×3 grid has 12).
* Marking the cell before checking the end, then never unmarking the end cell.
* Index arithmetic that underflows at the top or left edge (`checked_add_signed` here).

## Related lessons

[bfs](../../graphtraversal/bfs/README.md), [dfs](../../graphtraversal/dfs/README.md),
[nqueens](../nqueens/README.md).
