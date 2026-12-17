"""Unit tests for :mod:`algorithms.dynamicprogramming.editdistance`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.dynamicprogramming.editdistance import edit_distance

pytestmark = pytest.mark.unit


@pytest.mark.parametrize(
    ("a", "b", "expected"),
    [
        ("kitten", "sitting", 3),
        ("", "", 0),
        ("", "abc", 3),
        ("abc", "", 3),
        ("horse", "ros", 3),
        ("intention", "execution", 5),
        ("same", "same", 0),
        ("a", "b", 1),
        ("A", "a", 1),
        ("ab", "ba", 2),  # no transpositions
    ],
)
def test_edit_distance(a: str, b: str, expected: int) -> None:
    assert edit_distance(a, b) == expected


def test_edit_distance_is_symmetric() -> None:
    pairs = [("sunday", "saturday"), ("flaw", "lawn"), ("abcdef", "azced"), ("", "xyz")]
    for a, b in pairs:
        assert edit_distance(a, b) == edit_distance(b, a)


def test_edit_distance_is_bounded_by_the_longer_length() -> None:
    assert edit_distance("abc", "xyz") == 3
    assert edit_distance("abc", "wxyz") == 4
