"""Unit tests for :mod:`algorithms.backtracking.sudokusolver`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import copy

import pytest

from algorithms.backtracking.sudokusolver import sudoku_solve

pytestmark = pytest.mark.unit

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


def assert_valid_solution(grid: list[list[int]], puzzle: list[list[int]]) -> None:
    digits = set(range(1, 10))
    for i in range(9):
        assert set(grid[i]) == digits
        assert {grid[r][i] for r in range(9)} == digits
    for br in range(0, 9, 3):
        for bc in range(0, 9, 3):
            assert {grid[br + i][bc + j] for i in range(3) for j in range(3)} == digits
    for r in range(9):
        for c in range(9):
            if puzzle[r][c]:
                assert grid[r][c] == puzzle[r][c]


def test_solves_and_keeps_input() -> None:
    original = copy.deepcopy(PUZZLE)
    solved = sudoku_solve(PUZZLE)
    assert_valid_solution(solved, PUZZLE)
    assert PUZZLE == original


def test_already_solved_grid_is_returned_as_a_copy() -> None:
    solved = sudoku_solve(PUZZLE)
    again = sudoku_solve(solved)
    assert again == solved
    assert again is not solved


def test_empty_grid_gives_first_solution_in_search_order() -> None:
    first_row = sudoku_solve([[0] * 9 for _ in range(9)])[0]
    assert first_row == [1, 2, 3, 4, 5, 6, 7, 8, 9]


@pytest.mark.parametrize(
    "grid",
    [
        [[0] * 9 for _ in range(8)],  # 8 rows
        [[0] * 8 for _ in range(9)],  # short rows
        [[10] + [0] * 8] + [[0] * 9 for _ in range(8)],  # value out of range
        [[-1] + [0] * 8] + [[0] * 9 for _ in range(8)],
    ],
)
def test_rejects_malformed_grids(grid: list[list[int]]) -> None:
    with pytest.raises(ValueError):
        sudoku_solve(grid)


def test_rejects_clashing_givens() -> None:
    row_clash = copy.deepcopy(PUZZLE)
    row_clash[0][2] = 5
    box_clash = copy.deepcopy(PUZZLE)
    box_clash[1][1] = 8  # 8 is in the top-left box at (2, 2), not in row 1 or column 1
    for grid in (row_clash, box_clash):
        with pytest.raises(ValueError):
            sudoku_solve(grid)


def test_rejects_unsolvable_puzzle() -> None:
    grid = [[0] * 9 for _ in range(9)]
    grid[0] = [0, 1, 2, 3, 4, 5, 6, 7, 8]
    grid[1][0] = 9  # (0, 0) can only be 9, but 9 is in its column
    with pytest.raises(ValueError):
        sudoku_solve(grid)
