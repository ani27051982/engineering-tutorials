"""Unit tests for :mod:`algorithms.stringmatching.kmp`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.stringmatching.kmp import kmp_search, prefix_function

pytestmark = pytest.mark.unit


@pytest.mark.parametrize(
    ("pattern", "expected"),
    [
        ("", []),
        ("a", [0]),
        ("aaaa", [0, 1, 2, 3]),
        ("abcd", [0, 0, 0, 0]),
        ("aabaaab", [0, 1, 0, 1, 2, 2, 3]),
        ("abab", [0, 0, 1, 2]),
    ],
)
def test_prefix_function(pattern: str, expected: list[int]) -> None:
    assert prefix_function(pattern) == expected


def test_prefix_function_matches_definition() -> None:
    pattern = "abacabadabacaba"
    for i, value in enumerate(prefix_function(pattern)):
        s = pattern[: i + 1]
        longest = max(k for k in range(len(s)) if s[:k] == s[len(s) - k:])
        assert value == longest


@pytest.mark.parametrize(
    ("text", "pattern", "expected"),
    [
        ("ABABDABACDABABCABAB", "ABABCABAB", [10]),
        ("aaaa", "aa", [0, 1, 2]),
        ("abababab", "abab", [0, 2, 4]),
        ("abc", "abcd", []),
        ("abc", "abc", [0]),
        ("xyz", "a", []),
    ],
)
def test_kmp_search(text: str, pattern: str, expected: list[int]) -> None:
    assert kmp_search(text, pattern) == expected


def test_empty_pattern_is_an_error() -> None:
    with pytest.raises(ValueError):
        kmp_search("abc", "")
