"""Named regressions for the Z-algorithm.

The test name states the bug. If one of these fails, read its docstring before "fixing" the test.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.stringmatching.zalgorithm import z_array, z_search

pytestmark = pytest.mark.regression


def test_z_array_first_entry_is_the_length() -> None:
    """The z[0] = 0 convention contradicts the definition (the whole string matches itself)."""
    assert z_array("abc")[0] == 3


def test_z_search_needs_no_separator() -> None:
    """Joining pattern + '$' + text breaks when '$' occurs in the text and the pattern."""
    assert z_search("a$b$a$b", "$b") == [1, 5]
    assert z_search("$$$", "$$") == [0, 1]
