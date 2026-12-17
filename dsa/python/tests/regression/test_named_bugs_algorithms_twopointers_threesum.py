"""Named regressions for three sum.

The test name states the bug. If one of these fails, read its docstring before "fixing" the test.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.twopointers.threesum import three_sum

pytestmark = pytest.mark.regression


def test_three_sum_reports_each_value_triplet_once() -> None:
    """Without skipping repeated values, [-2, 0, 0, 2, 2] reports [-2, 0, 2] several times."""
    assert three_sum([-2, 0, 0, 2, 2], 0) == [[-2, 0, 2]]
    assert three_sum([0] * 10, 0) == [[0, 0, 0]]


def test_three_sum_honours_a_non_zero_target() -> None:
    """The classic interview version hard-codes target 0."""
    assert three_sum([1, 2, 3, 4], 6) == [[1, 2, 3]]
