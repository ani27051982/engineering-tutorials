# Backtracking

Build a solution one choice at a time, and undo the last choice as soon as it cannot lead to a valid solution. Every lesson follows the same skeleton: choose, recurse, un-choose; the pruning test decides how fast it is. Each algorithm lives in its own folder (`algorithms.backtracking.<folder>.<Class>`) with code, a README and tests.

| Folder | Class | Summary | Time | Space | Status |
|---|---|---|---|---|---|
| [nqueens](nqueens/README.md) | `NQueens` | place n queens so that none attack each other (column/diagonal arrays) | O(n!) | O(n) | done |
| [sudokusolver](sudokusolver/README.md) | `SudokuSolver` | fill a 9 × 9 grid under row/column/box constraints | exponential worst case | O(81) | done |
| [permutations](permutations/README.md) | `Permutations` | all orderings of n items, `used[]` positions in index order | O(n · n!) | O(n) | done |
| [subsets](subsets/README.md) | `Subsets` | all 2ⁿ subsets (the power set) in recursion pre-order | O(n · 2ⁿ) | O(n) | done |
| [ratinamaze](ratinamaze/README.md) | `RatInAMaze` | every simple path through a 0/1 grid, moves D, L, R, U | O(4^(rows·cols)) worst | O(rows · cols) | done |

Tests: one unit test class per lesson in `tests/unit/algorithms/backtracking/<folder>/`; the `backtracking.json` fixture in `tests/regression/algorithms/BacktrackingFixturesTest.java`; named bug regressions in `tests/regression/algorithms/BacktrackingNamedBugsTest.java`; cross-checks in `tests/integration/AlgorithmsMore*Test.java`.
