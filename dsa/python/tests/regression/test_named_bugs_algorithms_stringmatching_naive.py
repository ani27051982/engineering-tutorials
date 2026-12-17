"""Named regressions for naive string search.

The test name states the bug. If one of these fails, read its docstring before "fixing" the test.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.stringmatching.naive import naive_search

pytestmark = pytest.mark.regression


def test_naive_search_tries_the_last_alignment() -> None:
    """A loop bound of range(n - m) never finds a pattern equal to the whole text (or at the end)."""
    assert naive_search("abc", "abc") == [0]
    assert naive_search("xxab", "ab") == [2]


def test_naive_search_rejects_empty_pattern() -> None:
    """An empty pattern would 'match' at every index."""
    with pytest.raises(ValueError):
        naive_search("abc", "")
