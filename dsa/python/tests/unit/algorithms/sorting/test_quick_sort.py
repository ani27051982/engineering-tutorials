"""Unit tests for :mod:`algorithms.sorting.quicksort`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.sorting.quicksort import quick_sort
from tests.support import SORT_EDGE_CASES, random_int_lists

pytestmark = pytest.mark.unit


@pytest.mark.parametrize("values", SORT_EDGE_CASES, ids=repr)
def test_sorts_small_inputs(values: list[int]) -> None:
    assert quick_sort(values) == sorted(values)


def test_does_not_mutate_input() -> None:
    values = [3, 1, 2]
    result = quick_sort(values)
    assert values == [3, 1, 2]
    assert result is not values


def test_random_inputs() -> None:
    for values in random_int_lists(seed=1234):  # seeded: failures are reproducible
        assert quick_sort(values) == sorted(values)


def test_accepts_strings_and_tuples() -> None:
    assert quick_sort(["pear", "apple", "fig"]) == ["apple", "fig", "pear"]
    assert quick_sort([(2, "b"), (1, "z"), (2, "a")]) == [(1, "z"), (2, "a"), (2, "b")]


def test_large_sorted_and_equal_inputs() -> None:
    assert quick_sort(list(range(5000))) == list(range(5000))
    assert quick_sort([7] * 5000) == [7] * 5000
