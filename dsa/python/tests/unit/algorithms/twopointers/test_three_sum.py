"""Unit tests for :mod:`algorithms.twopointers.threesum`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import itertools

import pytest

from algorithms.twopointers.threesum import three_sum
from tests.support import random_int_lists

pytestmark = pytest.mark.unit


@pytest.mark.parametrize(
    ("nums", "target", "expected"),
    [
        ([-1, 0, 1, 2, -1, -4], 0, [[-1, -1, 2], [-1, 0, 1]]),
        ([], 0, []),
        ([1, 2], 3, []),
        ([0, 0, 0, 0], 0, [[0, 0, 0]]),
        ([1, 2, 3, 4], 6, [[1, 2, 3]]),
        ([1, 2, 3, 4, 5], 9, [[1, 3, 5], [2, 3, 4]]),
        ([1, 1, 1], 4, []),
    ],
)
def test_three_sum(nums: list[int], target: int, expected: list[list[int]]) -> None:
    assert three_sum(nums, target) == expected


@pytest.mark.parametrize("nums", random_int_lists(seed=9, count=40, low=-8, high=8, max_len=14))
def test_matches_brute_force(nums: list[int]) -> None:
    for target in (-3, 0, 4):
        brute = sorted({tuple(sorted(t)) for t in itertools.combinations(nums, 3) if sum(t) == target})
        assert three_sum(nums, target) == [list(t) for t in brute]


def test_input_is_not_mutated() -> None:
    nums = [3, -1, -2]
    three_sum(nums, 0)
    assert nums == [3, -1, -2]
