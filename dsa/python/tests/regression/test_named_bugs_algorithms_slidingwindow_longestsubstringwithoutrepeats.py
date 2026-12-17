"""Named regressions for longest substring without repeats.

The test name states the bug. If one of these fails, read its docstring before "fixing" the test.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.slidingwindow.longestsubstringwithoutrepeats import longest_substring_without_repeats

pytestmark = pytest.mark.regression


def test_window_start_never_moves_backwards() -> None:
    """Jumping start to an occurrence left of the window turns 'abba' into 'bba' (has a repeat)."""
    assert longest_substring_without_repeats("abba") == "ab"


def test_ties_keep_the_leftmost_window() -> None:
    """Updating on >= returns 'kew' for 'pwwkew'."""
    assert longest_substring_without_repeats("pwwkew") == "wke"
    assert longest_substring_without_repeats("aab") == "ab"
