"""Unit tests for :mod:`algorithms.dynamicprogramming.longestincreasingsubsequence`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import random

import pytest

from algorithms.dynamicprogramming.longestincreasingsubsequence import lis_length, lis_sequence

pytestmark = pytest.mark.unit


@pytest.mark.parametrize(
    ("nums", "length", "sequence"),
    [
        ([], 0, []),
        ([5], 1, [5]),
        ([10, 9, 2, 5, 3, 7, 101, 18], 4, [2, 5, 7, 101]),
        ([7, 7, 7, 7], 1, [7]),
        ([5, 4, 3, 2, 1], 1, [5]),
        ([1, 2, 3, 4, 5], 5, [1, 2, 3, 4, 5]),
        ([-3, -1, -2, 0, -5, 2], 4, [-3, -1, 0, 2]),
        ([1, 3, 3, 2, 2, 4, 4, 5], 4, [1, 3, 4, 5]),
    ],
)
def test_length_and_canonical_sequence(nums: list[int], length: int, sequence: list[int]) -> None:
    assert lis_length(nums) == length
    assert lis_sequence(nums) == sequence


def test_sequence_is_a_strictly_increasing_subsequence_of_the_right_length() -> None:
    rng = random.Random(7)
    for _ in range(200):
        nums = [rng.randint(-10, 10) for _ in range(rng.randint(0, 25))]
        seq = lis_sequence(nums)
        assert len(seq) == lis_length(nums)
        assert all(a < b for a, b in zip(seq, seq[1:]))
        it = iter(nums)
        assert all(x in it for x in seq)  # consuming iterator: order-preserving subsequence


def test_inputs_are_not_mutated() -> None:
    nums = [3, 1, 2]
    lis_length(nums)
    lis_sequence(nums)
    assert nums == [3, 1, 2]


def test_accepts_tuples() -> None:
    assert lis_length((1, 5, 2, 3)) == 3
    assert lis_sequence((1, 5, 2, 3)) == [1, 2, 3]
