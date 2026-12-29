# Sudoku solver

## What it is
Fill a 9×9 grid so that every row, every column and every 3×3 box contains the digits
1..9 exactly once. Empty cells are `0`.

```python
sudoku_solve(grid: Sequence[Sequence[int]]) -> list[list[int]]  # new grid, input untouched
```

Raises `ValueError`, checked in this order: not 9 rows of 9 cells; a value outside 0..9;
givens that already clash; no solution.

## How it works
1. Validate the shape and values, then check every given against the others
   (temporarily remove it, ask "could it be placed here?", put it back).
2. List the empty cells in row-major order.
3. `fill(k)`: for the `k`-th empty cell try digits 1..9 ascending. For a digit that does
   not appear in the cell's row, column or box, write it and call `fill(k + 1)`.
   * If that succeeds, the puzzle is solved.
   * If every digit fails, reset the cell to 0 and return failure: the caller moves on
     to its next digit. That reset is the backtracking step.
4. `fill(0)` failing means the puzzle has no solution.

The box containing `(r, c)` starts at `(3 * (r // 3), 3 * (c // 3))`; `//` is integer
division.

With several solutions this search order returns the first one it finds; the contract
fixes the order so every language agrees.

## Complexity
Worst case exponential, up to 9^(empty cells). Each check is O(9). With this plain
version the `unique solution` fixture puzzle takes 1,937 checks, and a hard 21-clue puzzle
took 445,778. O(81) space, recursion depth ≤ 81.

## When to use it
* Any constraint puzzle with small domains: Kakuro, KenKen, timetabling.
* Speed-ups: pick the empty cell with the fewest candidates first (MRV), keep bitmasks
  of used digits per row/column/box, or model it as exact cover (Knuth's Algorithm X).
* For large constraint problems use a SAT or CP solver.

## Usage
```python
from algorithms.backtracking.sudokusolver import sudoku_solve

puzzle = [[5, 3, 0, 0, 7, 0, 0, 0, 0], [6, 0, 0, 1, 9, 5, 0, 0, 0], [0, 9, 8, 0, 0, 0, 0, 6, 0],
          [8, 0, 0, 0, 6, 0, 0, 0, 3], [4, 0, 0, 8, 0, 3, 0, 0, 1], [7, 0, 0, 0, 2, 0, 0, 0, 6],
          [0, 6, 0, 0, 0, 0, 2, 8, 0], [0, 0, 0, 4, 1, 9, 0, 0, 5], [0, 0, 0, 0, 8, 0, 0, 7, 9]]
solved = sudoku_solve(puzzle)
assert solved[0] == [5, 3, 4, 6, 7, 8, 9, 1, 2]
assert puzzle[0][2] == 0   # input unchanged
```

## Common mistakes
* Box origin with true division (`3 * (r / 3)`), which gives a float and the wrong cell.
* Not resetting the cell to 0 when backtracking: a stale digit blocks later candidates.
* Not validating the givens: a grid with two 3s in a row then "solves" into nonsense or
  searches forever before failing.
* Solving in place and surprising the caller; this version copies.

## How to run
Run the demo in `main()` at the end of `sudoku_solver.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.backtracking.sudokusolver.sudoku_solver
```

## Related lessons
[N-queens](../nqueens/README.md) (same choose/check/undo skeleton),
[rat in a maze](../ratinamaze/README.md).
