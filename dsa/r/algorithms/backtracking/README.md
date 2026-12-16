# Backtracking (R)

Explore choices depth first and undo a choice as soon as it cannot lead to a solution.

| Algorithm | What it does | Complexity | Status |
|---|---|---|---|
| nqueens | place n queens so that none attack each other | O(n!) worst | coming |
| sudokusolver | fill a 9x9 grid respecting row, column and box rules | exponential worst case | coming |
| permutations | all orderings of a list | O(n·n!) | coming |
| subsets | all subsets (the power set) | O(n·2ⁿ) | coming |
| ratinamaze | a path through a grid maze | O(4^(rows·cols)) worst | coming |

Nothing is built here yet: this folder only reserves the category so
that lessons can be added without editing any shared file.

## Adding an algorithm here
Create `algorithms/backtracking/<algorithm>/` with the code (`<snake_case>.R`,
roxygen `#'` comments, Big-O in the doc comment) and a `README.md`, add
`tests/unit/test-algorithms_backtracking_<algorithm>.R`, and change the row above
from "coming" to a link. `load_all.R` finds the new file by itself; see
"Adding a lesson" in [`dsa/r/README.md`](../../README.md).
