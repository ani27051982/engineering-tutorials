"""Unit tests for :mod:`algorithms.stringmatching.naive`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.stringmatching.naive import naive_search

pytestmark = pytest.mark.unit


@pytest.mark.parametrize(
    ("text", "pattern", "expected"),
    [
        ("abababa", "aba", [0, 2, 4]),
        ("aaaa", "aa", [0, 1, 2]),
        ("abc", "abc", [0]),
        ("abc", "abcd", []),
        ("", "a", []),
        ("hello", "z", []),
        ("Aa", "a", [1]),
    ],
)
def test_naive_search(text: str, pattern: str, expected: list[int]) -> None:
    assert naive_search(text, pattern) == expected


def test_empty_pattern_is_an_error() -> None:
    with pytest.raises(ValueError):
        naive_search("abc", "")
