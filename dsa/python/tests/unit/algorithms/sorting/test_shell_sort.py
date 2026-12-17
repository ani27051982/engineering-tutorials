"""Unit tests for :mod:`algorithms.sorting.shellsort`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.sorting.shellsort import shell_gaps, shell_sort
from tests.support import SORT_EDGE_CASES, random_int_lists

pytestmark = pytest.mark.unit


@pytest.mark.parametrize("values", SORT_EDGE_CASES, ids=repr)
def test_sorts_small_inputs(values: list[int]) -> None:
    assert shell_sort(values) == sorted(values)


def test_does_not_mutate_input() -> None:
    values = [3, 1, 2]
    result = shell_sort(values)
    assert values == [3, 1, 2]
    assert result is not values


def test_random_inputs() -> None:
    for values in random_int_lists(seed=1234):  # seeded: failures are reproducible
        assert shell_sort(values) == sorted(values)


@pytest.mark.parametrize(("n", "gaps"), [(0, []), (1, []), (2, [1]), (10, [5, 2, 1]), (16, [8, 4, 2, 1])])
def test_shell_gaps_halve_down_to_one(n: int, gaps: list[int]) -> None:
    assert shell_gaps(n) == gaps


def test_accepts_strings() -> None:
    assert shell_sort(list("shellsort")) == sorted("shellsort")


def test_large_reverse_input() -> None:
    assert shell_sort(list(range(1000, 0, -1))) == list(range(1, 1001))
