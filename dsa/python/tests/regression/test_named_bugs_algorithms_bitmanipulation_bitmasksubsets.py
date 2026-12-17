"""Named regressions for bitmask subsets.

The test name states the bug. If one of these fails, read its docstring before "fixing" the test.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.bitmanipulation.bitmasksubsets import bitmask_subsets

pytestmark = pytest.mark.regression


def test_bit_i_selects_items_i() -> None:
    """Reading bit n-1-i makes mask 1 select the LAST item: [3] instead of [1]."""
    assert bitmask_subsets([1, 2, 3])[1] == [1]


def test_full_set_is_included() -> None:
    """Looping to 2^n - 2 (mask < 2^n - 1) drops the full set."""
    assert bitmask_subsets([1, 2, 3])[-1] == [1, 2, 3]
    assert len(bitmask_subsets([1, 2, 3])) == 8
