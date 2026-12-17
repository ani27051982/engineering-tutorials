"""Named regression: bubble sort stops after one swap-free pass.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.sorting.bubblesort import bubble_sort

pytestmark = pytest.mark.regression


def test_bubble_sort_no_early_exit() -> None:
    """Without the early exit sorted input costs n(n-1)/2 comparisons instead of n - 1."""
    comparisons = 0

    def counting_key(value: int) -> int:
        nonlocal comparisons
        comparisons += 1
        return value

    n = 2000
    assert bubble_sort(list(range(n)), key=counting_key) == list(range(n))
    assert comparisons == 2 * (n - 1)  # one pass, two key calls per comparison
