"""Unit tests for :mod:`algorithms.greedy.fractionalknapsack`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.greedy.fractionalknapsack import fractional_knapsack

pytestmark = pytest.mark.unit


@pytest.mark.parametrize(
    ("weights", "values", "capacity", "expected"),
    [
        ([10, 20, 30], [60, 100, 120], 50, 240.0),
        ([1, 2], [10, 20], 0, 0.0),
        ([], [], 10, 0.0),
        ([1, 2, 3], [6, 10, 12], 100, 28.0),
        ([5], [10], 4, 8.0),
        ([3], [10], 1, 10 / 3),
        ([4, 1, 3, 2], [8, 7, 9, 1], 5, 18.0),
        ([3, 2], [0, 5], 4, 5.0),
    ],
)
def test_fractional_knapsack(weights: list[int], values: list[int], capacity: int, expected: float) -> None:
    result = fractional_knapsack(weights, values, capacity)
    assert isinstance(result, float)
    assert result == pytest.approx(expected, abs=1e-9)


@pytest.mark.parametrize(
    ("weights", "values", "capacity"),
    [([0, 2], [5, 5], 3), ([-1], [5], 3), ([1], [1], -1), ([1, 2], [1], 3), ([1], [-1], 1)],
)
def test_fractional_knapsack_rejects_bad_input(weights: list[int], values: list[int], capacity: int) -> None:
    with pytest.raises(ValueError):
        fractional_knapsack(weights, values, capacity)


def test_never_exceeds_total_value_and_is_monotone_in_capacity() -> None:
    weights, values = [4, 2, 7, 1], [9, 3, 20, 1]
    previous = 0.0
    for cap in range(0, 20):
        current = fractional_knapsack(weights, values, cap)
        assert previous <= current <= sum(values)
        previous = current
