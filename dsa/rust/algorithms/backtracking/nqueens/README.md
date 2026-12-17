# N-Queens (Rust)

`n_queens_solutions` and `n_queens_count` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `backtracking_nqueens`.

```bash
cd dsa/rust
cargo run --example backtracking_nqueens    # or: make run EXAMPLE=backtracking_nqueens
```

## What it is

Place `n` queens on an `n × n` chessboard so that no two attack each other: no shared row, column
or diagonal. A solution is written as the queen's column in each row (row 0 first), so
`[1, 3, 0, 2]` is one of the two 4×4 solutions. The classic 8×8 board has 92.

## How it works

1. Fill the board row by row; every row gets exactly one queen.
2. In row `r`, try columns `0..n` in order. A column `c` is safe if no earlier queen uses column
   `c`, the diagonal `r − c` or the anti-diagonal `r + c`. Three boolean arrays answer that in O(1).
3. Place the queen (mark the three arrays), recurse into row `r + 1`, then remove it (unmark) and
   try the next column.
4. When `r == n`, every row has a queen: record the solution.

Trying columns in increasing order yields the solutions in lexicographic order. `n = 0` has one
solution, the empty board `[[]]`; `n = 2` and `n = 3` have none.

## Complexity

| | |
|---|---|
| Time | O(n!) worst case; pruning makes it far smaller in practice |
| Extra space | O(n) for the board and the three arrays (plus the output) |

## When to use it

The textbook introduction to backtracking and constraint propagation. For a *single* solution for
large n there are explicit constructions in O(n); for counting at large n, bitmask versions of
this same search are much faster.

## Usage

```rust
use dsa::algorithms::backtracking::nqueens::{n_queens_count, n_queens_solutions};

assert_eq!(n_queens_solutions(4), vec![vec![1, 3, 0, 2], vec![2, 0, 3, 1]]);
assert_eq!(n_queens_count(8), 92);
assert_eq!(n_queens_solutions(0), vec![Vec::<usize>::new()]);
```

`n` is a `usize`, so a negative board size cannot even be passed (the fixtures' `n = -1` error
case is rejected by the conversion to `usize`).

## Common mistakes

* Checking only one diagonal direction.
* Recording a board when a row has no safe column, which returns partial placements for n = 2, 3.
* Forgetting to unmark after the recursive call.
* Checking safety by scanning all earlier queens: correct, but O(n) per check instead of O(1).

## Related lessons

[sudokusolver](../sudokusolver/README.md), [permutations](../permutations/README.md) (N-Queens
solutions are permutations of the columns).
