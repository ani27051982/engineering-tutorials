"""Named regressions for merge sort inversion counting.

The test name states the bug. If one of these fails, read its docstring before "fixing" the test.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.divideandconquer.mergesort import merge_sort_count_inversions

pytestmark = pytest.mark.regression


def test_inversions_do_not_count_equal_values() -> None:
    """Taking from the right on ties (< instead of <=) counts equal pairs: [2,2,2,2] would give 6."""
    assert merge_sort_count_inversions([2, 2, 2, 2])["inversions"] == 0


def test_inversions_add_all_remaining_left_values() -> None:
    """Adding 1 instead of len(left) - i undercounts [3, 4, 1, 2] (4 inversions) as 2."""
    assert merge_sort_count_inversions([3, 4, 1, 2])["inversions"] == 4
