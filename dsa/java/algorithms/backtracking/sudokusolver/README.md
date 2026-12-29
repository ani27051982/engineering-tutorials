# Sudoku solver (`SudokuSolver`)

Fills a 9x9 sudoku (`0` = empty) so that every row, column and 3x3 box contains the digits
1..9 exactly once. Returns a new grid; the input is left unchanged.

## How it works
1. **Validate**, in this order: exactly 9 rows of 9 cells; every value in 0..9; the givens do
   not already clash (each given is checked against all other cells).
2. **Search**: find the next empty cell in row-major order. Try digits 1..9 ascending; a digit is
   allowed if it is not already in that row, column or box. The box of `(r, c)` starts at
   `(3 · (r / 3), 3 · (c / 3))` with integer division.
3. Place an allowed digit and recurse on the next empty cell. If the recursion succeeds, done.
4. If no digit works, reset the cell to `0` and return false, so the caller tries its next digit.
5. If the very first call fails, the puzzle has no solution (an error).

For a puzzle with several solutions, this cell and digit order decides which one is returned.

## Complexity
| Time | Space |
|---|---|
| exponential worst case (≤ 9^k for k empty cells); about 2,000 checks for an easy puzzle, hundreds of thousands for a hard one | O(81) grid copy + O(k) recursion |

## When to use it
- Any constraint-satisfaction problem with small domains: sudoku, kakuro, timetabling,
  map colouring.
- Faster solvers pick the cell with the fewest candidates first (MRV), keep bit masks per
  row/column/box, and propagate constraints (naked singles) before guessing; very hard
  instances call for exact cover (Dancing Links) or a SAT solver.

## Usage
```java
import algorithms.backtracking.sudokusolver.SudokuSolver;

int[][] solved = SudokuSolver.sudokuSolve(puzzle); // puzzle: int[9][9], 0 = empty
```
A wrong shape, a value outside 0..9, clashing givens, or an unsolvable puzzle throws
`IllegalArgumentException`.

## Common mistakes
- Wrong box origin (for example floating-point division in `3 * (r / 3)`).
- Not resetting the cell to 0 when backtracking, leaving a stale digit that blocks other cells.
- Accepting a grid whose givens already clash (the search may then "solve" around them).
- Solving the caller's grid in place.

## How to run
`SudokuSolver` has a `main` that demonstrates this lesson and prints each step. From the
repository root:
```bash
cd dsa/java
make run CLASS=algorithms.backtracking.sudokusolver.SudokuSolver
# or, without make:
mvn -q compile && java -cp target/classes algorithms.backtracking.sudokusolver.SudokuSolver
```

## Related lessons
- [nqueens](../nqueens/README.md): the same backtracking skeleton on a smaller rule set.
- [ratinamaze](../ratinamaze/README.md): backtracking over grid moves.
