"""Unit tests for :mod:`algorithms.slidingwindow.maxsumsubarray`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.slidingwindow.maxsumsubarray import max_sum_subarray
from tests.support import random_int_lists

pytestmark = pytest.mark.unit


@pytest.mark.parametrize(
    ("nums", "k", "expected"),
    [
        ([2, 1, 5, 1, 3, 2], 3, 9),
        ([-8, -7, -9], 1, -7),
        ([-8, -7, -9], 3, -24),
        ([5], 1, 5),
        ([1, 2, 3, 4], 2, 7),  # best window is the last one
        ([4, 3, 2, 1], 2, 7),  # best window is the first one
    ],
)
def test_max_sum_subarray(nums: list[int], k: int, expected: int) -> None:
    assert max_sum_subarray(nums, k) == expected


@pytest.mark.parametrize(("nums", "k"), [([], 1), ([1, 2], 0), ([1, 2], 3), ([1], -1)])
def test_rejects_bad_window(nums: list[int], k: int) -> None:
    with pytest.raises(ValueError):
        max_sum_subarray(nums, k)


@pytest.mark.parametrize("nums", [xs for xs in random_int_lists(seed=21, count=30) if xs])
def test_matches_brute_force(nums: list[int]) -> None:
    for k in range(1, len(nums) + 1):
        assert max_sum_subarray(nums, k) == max(sum(nums[i:i + k]) for i in range(len(nums) - k + 1))
