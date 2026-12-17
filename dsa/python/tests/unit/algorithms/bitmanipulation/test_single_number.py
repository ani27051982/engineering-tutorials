"""Unit tests for :mod:`algorithms.bitmanipulation.singlenumber`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.bitmanipulation.singlenumber import single_number

pytestmark = pytest.mark.unit


@pytest.mark.parametrize(
    ("nums", "expected"),
    [([2, 2, 1], 1), ([4, 1, 2, 1, 2], 4), ([7], 7), ([-3, 7, 7], -3), ([0, 5, 5], 0), ([2**31 - 1, 3, 3], 2**31 - 1)],
)
def test_single_number(nums: list[int], expected: int) -> None:
    assert single_number(nums) == expected


def test_order_does_not_matter() -> None:
    assert single_number([9, -4, 6, 9, 6]) == single_number([6, 6, 9, 9, -4]) == -4


def test_empty_is_an_error() -> None:
    with pytest.raises(ValueError):
        single_number([])
