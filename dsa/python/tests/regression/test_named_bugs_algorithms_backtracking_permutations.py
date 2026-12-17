"""Named regressions for permutations.

The test name states the bug. If one of these fails, read its docstring before "fixing" the test.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.backtracking.permutations import permutations

pytestmark = pytest.mark.regression


def test_permutations_follow_index_order_not_swap_order() -> None:
    """Swap-based generation yields [1,2,3],[1,3,2],[2,1,3],[2,3,1],[3,2,1],[3,1,2] (last two swapped)."""
    assert permutations([1, 2, 3])[-2:] == [[3, 1, 2], [3, 2, 1]]


def test_permutations_do_not_sort_the_input_first() -> None:
    """Sorting first would start [3, 1, 2] at [1, 2, 3]."""
    assert permutations([3, 1, 2])[:3] == [[3, 1, 2], [3, 2, 1], [1, 3, 2]]
