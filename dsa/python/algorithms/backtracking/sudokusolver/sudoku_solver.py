"""Sudoku solver: fill empty cells one by one, backtracking on dead ends.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Sequence

SIZE = 9
BOX = 3


def _can_place(grid: list[list[int]], row: int, col: int, digit: int) -> bool:
    """Return True if ``digit`` does not already appear in the row, column or 3x3 box of ``(row, col)``."""
    for k in range(SIZE):
        if grid[row][k] == digit or grid[k][col] == digit:
            return False
    top, left = BOX * (row // BOX), BOX * (col // BOX)  # integer division: the box's corner
    return all(grid[top + i][left + j] != digit for i in range(BOX) for j in range(BOX))


def sudoku_solve(grid: Sequence[Sequence[int]]) -> list[list[int]]:
    """Return the solved 9x9 grid (a new list; the input is not changed). ``0`` marks an empty cell.

    Backtracking: list the empty cells in row-major order; for the next empty cell try the
    digits 1..9 in ascending order, place the first one that fits and recurse; if the
    recursion fails, try the next digit; if none works, reset the cell to 0 and report
    failure to the caller, which then tries its own next digit. With several solutions
    this order returns the first one found.

    Errors are checked in this order, each raising ``ValueError``:

    1. not exactly 9 rows of 9 cells;
    2. a value outside 0..9;
    3. givens that already clash in a row, column or box;
    4. no solution.

    Complexity: exponential in the number of empty cells in the worst case
    (up to 9^empty), O(81) space. Recursion depth <= 81.
    """
    if len(grid) != SIZE or any(len(row) != SIZE for row in grid):
        raise ValueError("grid must be 9 rows of 9 cells")
    if any(not 0 <= value <= SIZE for row in grid for value in row):
        raise ValueError("cells must hold 0..9")
    board = [list(row) for row in grid]
    for r in range(SIZE):
        for c in range(SIZE):
            digit = board[r][c]
            if digit:
                board[r][c] = 0  # take it out so it does not clash with itself
                if not _can_place(board, r, c, digit):
                    raise ValueError(f"given {digit} at ({r}, {c}) clashes with another given")
                board[r][c] = digit
    empties = [(r, c) for r in range(SIZE) for c in range(SIZE) if board[r][c] == 0]

    def fill(k: int) -> bool:
        if k == len(empties):
            return True
        r, c = empties[k]
        for digit in range(1, SIZE + 1):
            if _can_place(board, r, c, digit):
                board[r][c] = digit
                if fill(k + 1):
                    return True
        board[r][c] = 0  # restore before backtracking, or later checks see a stale digit
        return False

    if not fill(0):
        raise ValueError("puzzle has no solution")
    return board


def main() -> None:
    """Solve a classic sudoku by backtracking, then a puzzle whose givens clash.

    Run from ``dsa/python``::

        python3 -m algorithms.backtracking.sudokusolver.sudoku_solver
    """
    print("== Sudoku solver ==")
    puzzle = [
        [5, 3, 0, 0, 7, 0, 0, 0, 0],
        [6, 0, 0, 1, 9, 5, 0, 0, 0],
        [0, 9, 8, 0, 0, 0, 0, 6, 0],
        [8, 0, 0, 0, 6, 0, 0, 0, 3],
        [4, 0, 0, 8, 0, 3, 0, 0, 1],
        [7, 0, 0, 0, 2, 0, 0, 0, 6],
        [0, 6, 0, 0, 0, 0, 2, 8, 0],
        [0, 0, 0, 4, 1, 9, 0, 0, 5],
        [0, 0, 0, 0, 8, 0, 0, 7, 9],
    ]
    # Try each digit in the first empty cell; undo it and try the next when a later cell gets stuck.
    solved = sudoku_solve(puzzle)
    print("sudoku_solve(puzzle) ->")
    for row in solved:
        print("  " + " ".join(str(d) for d in row))
    print(f"puzzle unchanged -> {puzzle[0]}")
    clashing = [row[:] for row in puzzle]
    clashing[0][2] = 5  # a second 5 in row 0
    try:
        sudoku_solve(clashing)
    except ValueError as error:
        print(f"sudoku_solve(two 5s in row 0) -> error: {error}")


if __name__ == "__main__":
    main()
