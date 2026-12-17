# Sudoku solver

Fill a 9x9 grid so that every row, column and 3x3 box contains the digits 1..9 exactly once.

File: [`sudoku-solver.js`](sudoku-solver.js) · API: `sudokuSolve(grid)` → solved grid (new array)

## How it works
1. Validate: 9 rows of 9 cells, values 0..9 (0 = empty), and no two givens already clash.
2. List the empty cells in row-major order.
3. For the next empty cell, try digits 1..9. A digit fits when it is not already in the cell's
   row, column or box (box origin `3 * floor(r / 3)`, `3 * floor(c / 3)`).
4. Place a fitting digit and recurse to the next empty cell. If the recursion fails, try the next
   digit; if no digit works, reset the cell to 0 and return failure to the previous cell.
5. Success when every empty cell is filled; failure at the top means the puzzle has no solution.

## Complexity
| | time | space |
|---|---|---|
| backtracking | O(9^m) worst case, m = empty cells | O(m) recursion + O(81) grid |

Real puzzles finish quickly because conflicts prune most branches early.

## When to use it
- Any constraint-satisfaction puzzle with small domains (Sudoku variants, KenKen, crosswords).
- To go faster: choose the empty cell with the fewest candidates first (MRV), keep bitmasks of
  used digits per row/column/box, or use Knuth's Dancing Links (exact cover).

## Usage
```js
import { sudokuSolve } from './sudoku-solver.js';

const solved = sudokuSolve(puzzle);   // a new 9x9 array; `puzzle` is unchanged
sudokuSolve([[1, 2, 3]]);             // throws RangeError (wrong shape)
```

## Common mistakes
- Box origin computed with float division (`3 * (r / 3)`), which indexes the wrong cells.
- Not resetting a cell to 0 when backtracking: later `canPlace` checks see a stale digit.
- Accepting a grid whose givens already clash: the search would "fail" for the wrong reason, or
  succeed around the clash.
- Solving in place and surprising the caller by mutating their grid.

## How to run
`sudoku-solver.js` ends with a small `main()` demo that prints each step. It runs only when
the file is executed directly; importing it (as the tests and `index.js` do) prints nothing.

```bash
cd dsa/nodejs
node algorithms/backtracking/sudokusolver/sudoku-solver.js
```

## Related lessons
[nqueens](../nqueens/README.md), [bitmasksubsets](../../bitmanipulation/bitmasksubsets/README.md)
(bitmask candidate sets).
