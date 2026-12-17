# Sudoku solver (R)

File: [`sudoku_solve.R`](sudoku_solve.R) · function `sudoku_solve(grid)`

## What it is
Fill a 9×9 grid (0 = empty) so that every row, column and 3×3 box holds the
digits 1..9 exactly once.

## How it works
1. Validate, in this order: 9 rows of 9 cells; every value a whole number
   0..9; the givens do not already clash.
2. List the empty cells in row-major order.
3. `fill(k)`: for digits 1..9 ascending, if the digit fits the k-th empty
   cell (row, column and box free), write it and recurse on `k + 1`. If no
   digit leads to a solution, reset the cell to 0 and return FALSE, which
   makes the caller try its next digit.
4. The box of cell `(r, c)` (1-based) starts at row `3·((r-1) %/% 3) + 1`.

## Complexity
| | Time | Space |
|---|---|---|
| `sudoku_solve` | exponential worst case (9^empty cells); fast on real puzzles | O(81) + recursion depth ≤ 81 |

## When to use it
Any constraint-satisfaction puzzle with small domains (Kakuro, KenKen, map
colouring); also a good model for "try, recurse, undo" with early pruning.

## When not to
For hard puzzles or generators, add the "most constrained cell first"
heuristic, candidate bitmasks, or use exact cover (Dancing Links) or a SAT
solver.

## API
`sudoku_solve(grid)`: the solved grid as a 9×9 numeric matrix (a new object;
the input is unchanged). `grid` is a 9×9 matrix or a list of 9 rows.
`tutorial_value_error` for a wrong shape, a value outside 0..9, givens that
clash, or a grid with no solution. With several solutions, the first in
row-major / ascending-digit order is returned.

## Usage
```r
source("load_all.R")
puzzle <- matrix(0, 9, 9); puzzle[1, ] <- c(5, 3, 0, 0, 7, 0, 0, 0, 0)
solved <- sudoku_solve(puzzle)
solved[1, ]   # 5 3 1 2 7 4 6 8 9 (one valid completion)
```

## Common mistakes
* Wrong box origin: `3 * (r / 3)` with real division is not a row number.
* Not restoring the cell to 0 on backtrack: stale digits block later tries.
* Accepting a grid whose givens already clash (it may even "solve").

## How to run
[`sudoku_solve.R`](sudoku_solve.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/backtracking/sudokusolver/sudoku_solve.R
```

## Related lessons
* [nqueens](../nqueens/README.md): the same backtracking skeleton.
* [ratinamaze](../ratinamaze/README.md): mark / recurse / unmark on a grid.
