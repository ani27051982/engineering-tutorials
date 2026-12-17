"""Unit tests for :mod:`algorithms.dynamicprogramming.coinchange`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.dynamicprogramming.coinchange import coin_change

pytestmark = pytest.mark.unit


@pytest.mark.parametrize(
    ("coins", "amount", "expected"),
    [([1, 2, 5], 11, 3), ([2], 3, -1), ([1], 0, 0), ([1, 3, 4], 6, 2), ([5, 10], 1, -1), ([], 0, 0), ([], 3, -1)],
)
def test_coin_change(coins: list[int], amount: int, expected: int) -> None:
    assert coin_change(coins, amount) == expected


def test_coin_change_rejects_bad_input() -> None:
    with pytest.raises(ValueError):
        coin_change([1], -1)
    with pytest.raises(ValueError):
        coin_change([0, 1], 3)
