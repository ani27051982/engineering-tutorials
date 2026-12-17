"""Named regressions for quickselect.

The test name states the bug. If one of these fails, read its docstring before "fixing" the test.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.divideandconquer.quickselect import quickselect

pytestmark = pytest.mark.regression


def test_quickselect_k_is_one_based() -> None:
    """Treating k as 0-based returns the second smallest for k = 1 and fails for k = n."""
    assert quickselect([5, 1, 4], 1) == 1
    assert quickselect([5, 1, 4], 3) == 5


def test_quickselect_terminates_on_all_equal_values() -> None:
    """A Hoare partition that never shrinks the range loops forever on equal keys."""
    assert quickselect([7] * 500, 250) == 7
