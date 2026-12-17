"""Unit tests for :mod:`algorithms.dynamicprogramming.knapsack`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.dynamicprogramming.knapsack import knapsack

pytestmark = pytest.mark.unit


@pytest.mark.parametrize(
    ("weights", "values", "capacity", "expected"),
    [
        ([1, 3, 4, 5], [1, 4, 5, 7], 7, 9),
        ([10, 20, 30], [60, 100, 120], 50, 220),
        ([5], [10], 4, 0),
        ([], [], 10, 0),
        ([2, 2, 2], [3, 3, 3], 6, 9),
    ],
)
def test_knapsack(weights: list[int], values: list[int], capacity: int, expected: int) -> None:
    assert knapsack(weights, values, capacity) == expected


def test_knapsack_takes_each_item_at_most_once() -> None:
    # An unbounded knapsack would take the 1-weight item 10 times (value 50).
    assert knapsack([1], [5], 10) == 5


def test_knapsack_rejects_bad_input() -> None:
    with pytest.raises(ValueError):
        knapsack([1, 2], [1], 3)
    with pytest.raises(ValueError):
        knapsack([1], [1], -1)
