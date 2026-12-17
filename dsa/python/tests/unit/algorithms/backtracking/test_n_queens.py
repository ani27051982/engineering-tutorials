"""Unit tests for :mod:`algorithms.backtracking.nqueens`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import itertools

import pytest

from algorithms.backtracking.nqueens import n_queens_count, n_queens_solutions

pytestmark = pytest.mark.unit


@pytest.mark.parametrize(("n", "count"), [(0, 1), (1, 1), (2, 0), (3, 0), (4, 2), (5, 10), (6, 4), (7, 40), (8, 92)])
def test_counts(n: int, count: int) -> None:
    assert n_queens_count(n) == count
    assert len(n_queens_solutions(n)) == count


def test_small_boards() -> None:
    assert n_queens_solutions(0) == [[]]
    assert n_queens_solutions(1) == [[0]]
    assert n_queens_solutions(2) == []
    assert n_queens_solutions(4) == [[1, 3, 0, 2], [2, 0, 3, 1]]


def test_solutions_are_valid_and_sorted() -> None:
    solutions = n_queens_solutions(6)
    assert solutions == sorted(solutions)
    for cols in solutions:
        assert sorted(cols) == list(range(6))
        for (r1, c1), (r2, c2) in itertools.combinations(enumerate(cols), 2):
            assert abs(c1 - c2) != r2 - r1


def test_negative_n_is_an_error() -> None:
    with pytest.raises(ValueError):
        n_queens_solutions(-1)
    with pytest.raises(ValueError):
        n_queens_count(-1)
