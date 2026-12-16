# Backtracking

Build a solution step by step, and undo the last step as soon as it cannot lead to a valid answer.

| Algorithm | Status | One line | Time | Space |
|---|---|---|---|---|
| [nqueens](nqueens/README.md) | ready | `n_queens_solutions(n)`, `n_queens_count(n)`: queens that do not attack each other | O(n!) | O(n) |
| [sudokusolver](sudokusolver/README.md) | ready | `sudoku_solve(grid)`: fill a 9x9 grid respecting row, column and box constraints | exponential worst case | O(81) |
| [permutations](permutations/README.md) | ready | `permutations(items)`: all orderings, unused positions in index order | O(n · n!) | O(n) beyond output |
| [subsets](subsets/README.md) | ready | `subsets(items)`: all 2^n subsets in pre-order | O(n · 2^n) | O(n) beyond output |
| [ratinamaze](ratinamaze/README.md) | ready | `rat_in_maze(grid)`: every simple path, marking and unmarking cells | O(4^(r·c)) worst | O(r · c) |

## Usage
```python
from algorithms.backtracking.nqueens import n_queens_count
from algorithms.backtracking.subsets import subsets

assert n_queens_count(8) == 92
assert subsets([1, 2]) == [[], [1], [1, 2], [2]]
```
