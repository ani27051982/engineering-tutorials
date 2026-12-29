# Sudoku solver (Go)

Package `tutorials/dsa/algorithms/backtracking/sudokusolver`, file `sudoku.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/backtracking/sudokusolver/demo
```

## What it is

Fill a 9x9 grid (0 = empty) so every row, column and 3x3 box holds the
digits 1..9 exactly once.

## How it works

1. Validate, in this order: 9 rows of 9 cells, every value in 0..9, no two
   givens clash. Each failure is its own sentinel error.
2. Copy the grid and list the empty cells in row-major order.
3. `fill(k)`: for the k-th empty cell try digits 1..9 ascending; place one
   that does not clash and recurse to `k + 1`.
4. If no digit works, reset the cell to 0 and return false: the caller tries
   its next digit (backtrack). `fill` past the last cell means solved.
5. No solution at all is `ErrNoSolution`.

The box of `(r, c)` starts at `(3*(r/3), 3*(c/3))`, integer division.

## Complexity

| | Time | Space |
|---|---|---|
| `SudokuSolve` | O(9^e) worst case, e = empty cells | O(81) + recursion depth e |

Real puzzles need far fewer steps, because most branches die after a few
cells: about 2,000 digit checks for an easy one, hundreds of thousands for a
hard one.

## When to use it

Small constraint-satisfaction problems. For harder ones, add "most
constrained cell first" (MRV), bit-mask candidate sets, or Knuth's Dancing
Links (exact cover).

## API

```go
func SudokuSolve(grid [][]int) ([][]int, error)
// ErrShape, ErrValueOutOfRange, ErrClashingGivens, ErrNoSolution
```

## Usage

```go
solved, err := sudokusolver.SudokuSolve(grid) // grid is unchanged
```

## Common mistakes

* **Wrong box origin**, e.g. `3*r/3` (which is just `r`) or float division.
* **Not resetting the cell to 0** when backtracking: later checks see a
  digit that is no longer there.
* **Skipping the givens check**: a grid whose givens already clash can come
  back "solved".

## Related lessons

* [N-queens](../nqueens/README.md): the same place / recurse / undo loop.
