# Sudoku solver (Rust)

`sudoku_solve` and `parse_grid` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `backtracking_sudokusolver`.

```bash
cd dsa/rust
cargo run --example backtracking_sudokusolver    # or: make run EXAMPLE=backtracking_sudokusolver
```

## What it is

Complete a 9×9 grid (`0` = empty) so that every row, every column and every 3×3 box contains the
digits 1–9 exactly once. `sudoku_solve` returns a new solved grid; the input is not changed.

## How it works

1. **Validate**: the grid must be 9 rows of 9 cells (`parse_grid` checks that for nested `Vec`s),
   values in 0..=9, and the givens must not already clash in a row, column or box.
2. List the empty cells in row-major order.
3. Fill them recursively: for the current cell try digits 1..9 ascending; for each digit that is
   legal (not in the row, the column, or the box starting at `(3·(r/3), 3·(c/3))`), write it and
   recurse into the next empty cell.
4. If no digit works, reset the cell to 0 and return failure so the previous cell tries its next
   digit. If the last cell is filled, the grid is solved.

The fixed order (row-major cells, ascending digits) makes a grid with several solutions always
return the same, first one. Errors, checked in this order: wrong shape, value out of range,
clashing givens, no solution.

## Complexity

| | |
|---|---|
| Time | exponential worst case (up to 9^k for k empty cells); an easy puzzle needs about 2,000 checks, a hard one hundreds of thousands |
| Space | O(81): the grid and the list of empty cells; recursion depth ≤ 81 |

## When to use it

Small constraint-satisfaction problems where plain backtracking is fast enough. For hard instances
add heuristics: pick the cell with the fewest candidates (MRV), keep candidate bitmasks, or use
Knuth's Dancing Links (exact cover).

## Usage

```rust
use dsa::algorithms::backtracking::sudokusolver::{parse_grid, sudoku_solve, SudokuError};

let mut rows = vec![vec![0i64; 9]; 9];
rows[0] = vec![5, 3, 0, 0, 7, 0, 0, 0, 0];
let solved = sudoku_solve(&parse_grid(&rows)?)?;
assert_eq!(solved[0][..2], [5, 3]);

rows[0][1] = 5; // two 5s in row 0
assert!(matches!(sudoku_solve(&parse_grid(&rows)?), Err(SudokuError::ClashingGivens { .. })));
```

## Common mistakes

* Wrong box origin, for example `3 * r / 3` (that is just `r`) or float division.
* Not resetting the cell to 0 on backtrack: later checks see a phantom digit.
* Accepting a grid whose givens already clash (the search may then "solve" around the clash).
* Mutating the caller's grid.

## Related lessons

[nqueens](../nqueens/README.md), [ratinamaze](../ratinamaze/README.md).
