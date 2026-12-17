"""Unit tests for :mod:`algorithms.sorting.bubblesort`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from algorithms.sorting.bubblesort import bubble_sort
from tests.support import SORT_EDGE_CASES, random_int_lists

pytestmark = pytest.mark.unit


@pytest.mark.parametrize("values", SORT_EDGE_CASES, ids=repr)
def test_sorts_small_inputs(values: list[int]) -> None:
    assert bubble_sort(values) == sorted(values)


def test_does_not_mutate_input() -> None:
    values = [3, 1, 2]
    result = bubble_sort(values)
    assert values == [3, 1, 2]
    assert result is not values


def test_random_inputs() -> None:
    for values in random_int_lists(seed=1234):  # seeded: failures are reproducible
        assert bubble_sort(values) == sorted(values)


def test_accepts_strings() -> None:
    assert bubble_sort(["pear", "apple", "fig"]) == ["apple", "fig", "pear"]


def test_key_sorts_records_stably() -> None:
    records: list[list[Any]] = [[2, "z"], [1, "y"], [2, "x"], [1, "w"]]
    assert bubble_sort(records, key=lambda r: r[0]) == [[1, "y"], [1, "w"], [2, "z"], [2, "x"]]


class CountingKey:
    """A key function that counts how often it is called."""

    def __init__(self) -> None:
        self.calls = 0

    def __call__(self, value: int) -> int:
        self.calls += 1
        return value


def test_sorted_input_takes_a_single_pass() -> None:
    # One pass over n elements makes n - 1 comparisons, i.e. 2 * (n - 1) key calls.
    key = CountingKey()
    assert bubble_sort(list(range(100)), key=key) == list(range(100))
    assert key.calls == 2 * 99
