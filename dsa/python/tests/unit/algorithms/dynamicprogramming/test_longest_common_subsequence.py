"""Unit tests for :mod:`algorithms.dynamicprogramming.longestcommonsubsequence`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.dynamicprogramming.longestcommonsubsequence import lcs

pytestmark = pytest.mark.unit


@pytest.mark.parametrize(
    ("a", "b", "expected"),
    [("abcde", "ace", 3), ("abc", "def", 0), ("", "abc", 0), ("AGGTAB", "GXTXAYB", 4), ("same", "same", 4)],
)
def test_lcs(a: str, b: str, expected: int) -> None:
    assert lcs(a, b) == expected
    assert lcs(b, a) == expected  # LCS is symmetric
