"""Unit tests for :mod:`algorithms.twopointers.pairsum`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.twopointers.pairsum import pair_sum

pytestmark = pytest.mark.unit


@pytest.mark.parametrize(
    ("values", "target", "expected"),
    [([1, 2, 4, 7, 11, 15], 15, [2, 4]), ([1, 2, 3], 7, []), ([], 0, []), ([5], 10, []), ([-3, -1, 0, 2, 5], -1, [0, 3])],
)
def test_pair_sum(values: list[int], target: int, expected: list[int]) -> None:
    assert pair_sum(values, target) == expected


def test_pair_sum_uses_two_distinct_indexes() -> None:
    assert pair_sum([3], 6) == []
    assert pair_sum([3, 3], 6) == [0, 1]
