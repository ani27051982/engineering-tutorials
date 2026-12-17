"""Named regressions for longest increasing subsequence.

The test name states the bug. If one of these fails, read its docstring before "fixing" the test.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.dynamicprogramming.longestincreasingsubsequence import lis_length, lis_sequence

pytestmark = pytest.mark.regression


def test_lis_is_strict_so_equal_values_count_once() -> None:
    """A non-strict comparison or bisect_right in patience sorting gives 4 for [7, 7, 7, 7]."""
    assert lis_length([7, 7, 7, 7]) == 1
    assert lis_sequence([7, 7, 7, 7]) == [7]


def test_lis_sequence_is_canonical_not_patience_reconstruction() -> None:
    """Rebuilding from the patience piles returns [2, 3, 7, 18]; the canonical answer has the smallest indices."""
    assert lis_sequence([10, 9, 2, 5, 3, 7, 101, 18]) == [2, 5, 7, 101]
