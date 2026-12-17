"""Named regressions for the fixed-size window maximum sum.

The test name states the bug. If one of these fails, read its docstring before "fixing" the test.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.slidingwindow.maxsumsubarray import max_sum_subarray

pytestmark = pytest.mark.regression


def test_max_sum_subarray_does_not_start_best_at_zero() -> None:
    """Initialising best to 0 returns 0 for an all-negative input."""
    assert max_sum_subarray([-8, -7, -9], 1) == -7


def test_max_sum_subarray_considers_the_last_window() -> None:
    """An off-by-one loop bound never looks at the final window [3, 4]."""
    assert max_sum_subarray([1, 2, 3, 4], 2) == 7
