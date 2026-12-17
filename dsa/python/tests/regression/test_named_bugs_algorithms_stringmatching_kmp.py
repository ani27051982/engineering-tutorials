"""Named regressions for KMP.

The test name states the bug. If one of these fails, read its docstring before "fixing" the test.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.stringmatching.kmp import kmp_search, prefix_function

pytestmark = pytest.mark.regression


def test_kmp_falls_back_after_a_match_so_overlaps_are_found() -> None:
    """Resetting k to 0 after a match finds [0, 2] instead of [0, 1, 2] and misses self-overlaps."""
    assert kmp_search("aaaa", "aa") == [0, 1, 2]
    assert kmp_search("abababab", "abab") == [0, 2, 4]


def test_prefix_function_starts_at_zero_not_minus_one() -> None:
    """The pi[0] = -1 convention from some textbooks must not leak into the output."""
    assert prefix_function("a") == [0]
    assert prefix_function("abab")[0] == 0
