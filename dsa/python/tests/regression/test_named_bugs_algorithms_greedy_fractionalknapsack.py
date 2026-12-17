"""Named regressions for fractional knapsack.

The test name states the bug. If one of these fails, read its docstring before "fixing" the test.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.greedy.fractionalknapsack import fractional_knapsack

pytestmark = pytest.mark.regression


def test_fractional_knapsack_uses_true_division_for_the_fraction() -> None:
    """Integer division gives 3 instead of 3.333... for one third of value 10."""
    assert abs(fractional_knapsack([3], [10], 1) - 10 / 3) <= 1e-9


def test_fractional_knapsack_orders_by_ratio_not_value_or_weight() -> None:
    """Greedy by largest value gives 13 and by lightest weight 14; by value/weight ratio it is 18."""
    assert fractional_knapsack([4, 1, 3, 2], [8, 7, 9, 1], 5) == 18.0
