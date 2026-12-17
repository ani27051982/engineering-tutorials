"""Named regressions for minimum window substring.

The test name states the bug. If one of these fails, read its docstring before "fixing" the test.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.slidingwindow.minimumwindowsubstring import minimum_window_substring

pytestmark = pytest.mark.regression


def test_minimum_window_respects_multiplicity() -> None:
    """Treating t as a set accepts 'a' for t = 'aa'."""
    assert minimum_window_substring("a", "aa") == ""


def test_minimum_window_is_case_sensitive() -> None:
    """Case folding returns 'aA' for ('aAbB', 'ab')."""
    assert minimum_window_substring("aAbB", "ab") == "aAb"
