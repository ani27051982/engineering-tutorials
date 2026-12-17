"""Named regressions for the sudoku solver.

The test name states the bug. If one of these fails, read its docstring before "fixing" the test.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import copy

import pytest

from algorithms.backtracking.sudokusolver import sudoku_solve

pytestmark = pytest.mark.regression

PUZZLE = [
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


def test_sudoku_restores_cells_when_backtracking() -> None:
    """Leaving a stale digit in a cell after a dead end blocks the real answer (this puzzle needs backtracking)."""
    solved = sudoku_solve(PUZZLE)
    assert all(sorted(row) == list(range(1, 10)) for row in solved)
    assert all(sorted(solved[r][c] for r in range(9)) == list(range(1, 10)) for c in range(9))
    for r in range(9):
        for c in range(9):
            if PUZZLE[r][c]:
                assert solved[r][c] == PUZZLE[r][c]


def test_sudoku_box_origin_uses_integer_division() -> None:
    """A box origin from true division (3 * (r / 3)) checks the wrong cells and misses this clash."""
    grid = [[0] * 9 for _ in range(9)]
    grid[4][4] = 5
    grid[5][3] = 5  # same middle box, different row and column
    with pytest.raises(ValueError):
        sudoku_solve(grid)


def test_sudoku_rejects_clashing_givens_instead_of_searching() -> None:
    """Without validating givens, two 3s in row 0 would be accepted or searched exhaustively."""
    grid = copy.deepcopy(PUZZLE)
    grid[0][0] = grid[0][1] = 3
    with pytest.raises(ValueError):
        sudoku_solve(grid)
