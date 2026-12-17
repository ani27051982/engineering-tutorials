"""Unit tests for :mod:`algorithms.sorting.radixsort`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from algorithms.sorting.radixsort import radix_sort
from tests.support import SORT_EDGE_CASES, random_int_lists

pytestmark = pytest.mark.unit


@pytest.mark.parametrize("values", SORT_EDGE_CASES, ids=repr)
def test_sorts_small_inputs(values: list[int]) -> None:
    assert radix_sort(values) == sorted(values)


def test_does_not_mutate_input() -> None:
    values = [3, 1, 2]
    result = radix_sort(values)
    assert values == [3, 1, 2]
    assert result is not values


def test_random_inputs() -> None:
    for values in random_int_lists(seed=1234):  # seeded: failures are reproducible
        assert radix_sort(values) == sorted(values)


def test_multi_digit_and_negative_values() -> None:
    values = [170, -45, 75, -90, -802, 24, -2, 66, 0]
    assert radix_sort(values) == sorted(values)


def test_single_value_and_all_equal_need_one_pass() -> None:
    assert radix_sort([7]) == [7]
    assert radix_sort([-3, -3, -3]) == [-3, -3, -3]


def test_wide_range_values() -> None:
    values = [10**9, -(10**9), 0, 123456789, -987654321]
    assert radix_sort(values) == sorted(values)


def test_key_sorts_records_stably() -> None:
    records: list[list[Any]] = [[45, "d"], [-5, "c"], [45, "b"], [-5, "a"]]
    assert radix_sort(records, key=lambda r: r[0]) == [[-5, "c"], [-5, "a"], [45, "d"], [45, "b"]]
