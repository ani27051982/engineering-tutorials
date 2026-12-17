"""Named regressions for edit distance.

The test name states the bug. If one of these fails, read its docstring before "fixing" the test.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.dynamicprogramming.editdistance import edit_distance

pytestmark = pytest.mark.regression


def test_edit_distance_borders_are_initialised_to_index() -> None:
    """A first row/column of zeros makes the distance to an empty string 0 instead of its length."""
    assert edit_distance("", "abc") == 3
    assert edit_distance("abcd", "") == 4


def test_edit_distance_substitution_costs_one_not_two() -> None:
    """Charging delete + insert for a substitution turns 'kitten' -> 'sitting' into 5."""
    assert edit_distance("kitten", "sitting") == 3


def test_edit_distance_is_case_sensitive() -> None:
    """Case folding would make 'A' and 'a' equal."""
    assert edit_distance("A", "a") == 1
