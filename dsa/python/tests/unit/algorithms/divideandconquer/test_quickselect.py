"""Unit tests for :mod:`algorithms.divideandconquer.quickselect`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.divideandconquer.quickselect import quickselect
from tests.support import random_int_lists

pytestmark = pytest.mark.unit


@pytest.mark.parametrize(
    ("items", "k", "expected"),
    [([3, 2, 1, 5, 6, 4], 2, 2), ([3, 2, 3, 1, 2, 4, 5, 5, 6], 4, 3), ([7], 1, 7), ([5, 5, 5], 2, 5), ([-1, -5, 3], 1, -5)],
)
def test_quickselect(items: list[int], k: int, expected: int) -> None:
    assert quickselect(items, k) == expected


@pytest.mark.parametrize("items", [xs for xs in random_int_lists(seed=5, count=40) if xs])
def test_every_k_matches_sorting(items: list[int]) -> None:
    ordered = sorted(items)
    for k in range(1, len(items) + 1):
        assert quickselect(items, k) == ordered[k - 1]


@pytest.mark.parametrize(("items", "k"), [([], 1), ([1, 2], 0), ([1, 2], 3), ([1], -1)])
def test_rejects_k_out_of_range(items: list[int], k: int) -> None:
    with pytest.raises(ValueError):
        quickselect(items, k)


def test_input_is_not_mutated() -> None:
    items = [9, 1, 8, 2]
    quickselect(items, 2)
    assert items == [9, 1, 8, 2]


def test_sorted_input_worst_case_still_terminates() -> None:
    items = list(range(2000))
    assert quickselect(items, 1) == 0
    assert quickselect([4] * 2000, 1000) == 4
