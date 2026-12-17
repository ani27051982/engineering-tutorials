"""Unit tests for :mod:`algorithms.sorting.bucketsort`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from algorithms.sorting.bucketsort import bucket_sort
from tests.support import SORT_EDGE_CASES, random_int_lists

pytestmark = pytest.mark.unit


@pytest.mark.parametrize("values", SORT_EDGE_CASES, ids=repr)
def test_sorts_small_inputs(values: list[int]) -> None:
    assert bucket_sort(values) == sorted(values)


def test_does_not_mutate_input() -> None:
    values = [3, 1, 2]
    result = bucket_sort(values)
    assert values == [3, 1, 2]
    assert result is not values


def test_random_inputs() -> None:
    for values in random_int_lists(seed=1234):  # seeded: failures are reproducible
        assert bucket_sort(values) == sorted(values)


def test_maximum_lands_in_last_bucket() -> None:
    # With width = max - min (no + 1) the maximum would map to bucket n.
    assert bucket_sort([10, 0, 10, 5]) == [0, 5, 10, 10]


def test_all_in_one_bucket_still_sorts() -> None:
    values = [1, 1000000, 2, 3, 4, 5]  # five keys share bucket 0
    assert bucket_sort(values) == sorted(values)


def test_wide_range_values() -> None:
    values = [10**9, -(10**9), 0, 123456789, -987654321]
    assert bucket_sort(values) == sorted(values)


def test_key_sorts_records_stably() -> None:
    records: list[list[Any]] = [[3, "d"], [1, "c"], [3, "b"], [1, "a"]]
    assert bucket_sort(records, key=lambda r: r[0]) == [[1, "c"], [1, "a"], [3, "d"], [3, "b"]]
