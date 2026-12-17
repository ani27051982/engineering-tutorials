"""Regression: algorithms/backtracking.json (n-queens, sudoku, permutations, subsets, rat in a maze).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from algorithms.backtracking.nqueens import n_queens_count, n_queens_solutions
from algorithms.backtracking.permutations import permutations
from algorithms.backtracking.ratinamaze import rat_in_maze
from algorithms.backtracking.subsets import subsets
from algorithms.backtracking.sudokusolver import sudoku_solve
from tests.support import ERROR, assert_same, load_fixture
from tests.support_more import case_id, expect

pytestmark = pytest.mark.regression

BACKTRACKING = load_fixture("algorithms/backtracking.json")


def test_every_key_is_replayed() -> None:
    assert set(BACKTRACKING) == {"n_queens", "sudoku", "permutations", "subsets", "rat_in_maze"}


@pytest.mark.parametrize("case", BACKTRACKING["n_queens"], ids=lambda c: f"n={c['n']}")
def test_n_queens(case: dict[str, Any]) -> None:
    n = case["n"]
    if case["count"] == ERROR:
        with pytest.raises(ValueError):
            n_queens_count(n)
        with pytest.raises(ValueError):
            n_queens_solutions(n)
        return
    assert_same(n_queens_count(n), case["count"], f"n={n} count")
    if "solutions" in case:  # only present for n <= 6
        assert_same(n_queens_solutions(n), case["solutions"], f"n={n} solutions")


@pytest.mark.parametrize("case", BACKTRACKING["sudoku"], ids=case_id)
def test_sudoku(case: dict[str, Any]) -> None:
    expect(lambda: sudoku_solve(case["grid"]), case["expected"], case["name"])


@pytest.mark.parametrize("case", BACKTRACKING["permutations"], ids=case_id)
def test_permutations(case: dict[str, Any]) -> None:
    assert_same(permutations(case["items"]), case["expected"], case["name"])


@pytest.mark.parametrize("case", BACKTRACKING["subsets"], ids=case_id)
def test_subsets(case: dict[str, Any]) -> None:
    assert_same(subsets(case["items"]), case["expected"], case["name"])


@pytest.mark.parametrize("case", BACKTRACKING["rat_in_maze"], ids=case_id)
def test_rat_in_maze(case: dict[str, Any]) -> None:
    expect(lambda: rat_in_maze(case["grid"]), case["expected"], case["name"])
