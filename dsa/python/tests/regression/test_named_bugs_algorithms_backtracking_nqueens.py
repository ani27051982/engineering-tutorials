"""Named regressions for n-queens.

The test name states the bug. If one of these fails, read its docstring before "fixing" the test.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.backtracking.nqueens import n_queens_count, n_queens_solutions

pytestmark = pytest.mark.regression


def test_n_queens_checks_both_diagonal_directions() -> None:
    """Checking only one diagonal accepts [0, 1, 2, 3]-like boards and overcounts n = 4."""
    assert n_queens_count(4) == 2
    assert n_queens_count(8) == 92


def test_n_queens_two_and_three_have_no_solution_not_a_partial_board() -> None:
    """Recording a board when the search runs out of columns returns partial placements."""
    assert n_queens_solutions(2) == []
    assert n_queens_solutions(3) == []
