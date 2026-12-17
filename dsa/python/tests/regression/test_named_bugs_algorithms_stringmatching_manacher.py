"""Named regressions for Manacher's algorithm.

The test name states the bug. If one of these fails, read its docstring before "fixing" the test.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.stringmatching.manacher import manacher

pytestmark = pytest.mark.regression


def test_manacher_finds_even_length_palindromes() -> None:
    """Only odd-length centres return 'c' for 'cbbd'."""
    assert manacher("cbbd") == "bb"


def test_manacher_returns_the_leftmost_on_ties() -> None:
    """Keeping the last best returns 'aba' for 'babad'."""
    assert manacher("babad") == "bab"
