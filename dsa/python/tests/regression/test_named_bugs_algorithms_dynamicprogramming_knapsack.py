"""Named regressions for the 0/1 knapsack.

The test name states the bug. If one of these fails, read its docstring before "fixing" the test.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.dynamicprogramming.knapsack import knapsack

pytestmark = pytest.mark.regression


def test_knapsack_total_above_32_bits() -> None:
    """A 32-bit table wraps the total of two items worth 2e9 each and answers 2e9 instead.

    Python integers have no limit, but the same table in a fixed-width array (``array('i')``,
    a NumPy ``int32`` array) or in another language does.
    """
    assert knapsack([1, 1], [2_000_000_000, 2_000_000_000], 2) == 4_000_000_000
