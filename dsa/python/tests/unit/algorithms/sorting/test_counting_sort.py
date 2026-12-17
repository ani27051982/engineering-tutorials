"""Unit tests for :mod:`algorithms.sorting.countingsort`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from algorithms.sorting.countingsort import counting_sort
from tests.support import SORT_EDGE_CASES, random_int_lists

pytestmark = pytest.mark.unit


@pytest.mark.parametrize("values", SORT_EDGE_CASES, ids=repr)
def test_sorts_small_inputs(values: list[int]) -> None:
    assert counting_sort(values) == sorted(values)


def test_does_not_mutate_input() -> None:
    values = [3, 1, 2]
    result = counting_sort(values)
    assert values == [3, 1, 2]
    assert result is not values


def test_random_inputs() -> None:
    for values in random_int_lists(seed=1234):  # seeded: failures are reproducible
        assert counting_sort(values) == sorted(values)


def test_handles_negative_values_by_offsetting() -> None:
    # Counts are indexed by value - min, so negatives need no special path.
    assert counting_sort([-3, -1, -2, -3]) == [-3, -3, -2, -1]


def test_key_places_whole_records_stably() -> None:
    # Placement walks the input right to left, so equal keys keep input order.
    records: list[list[Any]] = [[2, "z"], [-1, "y"], [2, "x"], [-1, "w"]]
    assert counting_sort(records, key=lambda r: r[0]) == [[-1, "y"], [-1, "w"], [2, "z"], [2, "x"]]
