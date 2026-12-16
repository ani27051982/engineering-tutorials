# Backtracking (R)

Explore choices depth first and undo a choice as soon as it cannot lead to a solution.

| Algorithm | What it does | Complexity | Status |
|---|---|---|---|
| [nqueens](nqueens/README.md) | all placements of n non-attacking queens, lexicographic (`n_queens_solutions`, `n_queens_count`) | O(n!) worst | built |
| [sudokusolver](sudokusolver/README.md) | fill a 9x9 grid respecting row, column and box rules (`sudoku_solve`) | exponential worst case | built |
| [permutations](permutations/README.md) | all orderings, unused positions in increasing order (`permutations`) | O(n·n!) | built |
| [subsets](subsets/README.md) | the power set in backtracking pre-order (`subsets`) | O(n·2ⁿ) | built |
| [ratinamaze](ratinamaze/README.md) | every simple path through a 0/1 grid, moves D, L, R, U (`rat_in_maze`) | O(4^(rows·cols)) worst | built |

## Adding an algorithm here
Create `algorithms/backtracking/<algorithm>/` with the code (`<snake_case>.R`,
roxygen `#'` comments, Big-O in the doc comment) and a `README.md`, add
`tests/unit/test-algorithms_backtracking_<algorithm>.R`, and change the row above
from "coming" to a link. `load_all.R` finds the new file by itself; see
"Adding a lesson" in [`dsa/r/README.md`](../../README.md).
