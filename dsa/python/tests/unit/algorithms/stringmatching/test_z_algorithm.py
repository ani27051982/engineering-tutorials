"""Unit tests for :mod:`algorithms.stringmatching.zalgorithm`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import random

import pytest

from algorithms.stringmatching.zalgorithm import z_array, z_search

pytestmark = pytest.mark.unit


@pytest.mark.parametrize(
    ("text", "expected"),
    [("", []), ("a", [1]), ("aaaa", [4, 3, 2, 1]), ("aabxaab", [7, 1, 0, 0, 3, 1, 0]), ("abc", [3, 0, 0])],
)
def test_z_array(text: str, expected: list[int]) -> None:
    assert z_array(text) == expected


def test_z_array_matches_definition() -> None:
    rng = random.Random(2)
    for _ in range(100):
        s = "".join(rng.choice("ab") for _ in range(rng.randint(0, 20)))
        for i, value in enumerate(z_array(s)):
            k = 0
            while i + k < len(s) and s[k] == s[i + k]:
                k += 1
            assert value == k


@pytest.mark.parametrize(
    ("text", "pattern", "expected"),
    [
        ("aaaa", "aa", [0, 1, 2]),
        ("a$b$a$b", "$b", [1, 5]),  # no separator needed, so '$' in the text is fine
        ("abc", "abcd", []),
        ("abc", "abc", [0]),
        ("", "a", []),
    ],
)
def test_z_search(text: str, pattern: str, expected: list[int]) -> None:
    assert z_search(text, pattern) == expected


def test_empty_pattern_is_an_error() -> None:
    with pytest.raises(ValueError):
        z_search("abc", "")
