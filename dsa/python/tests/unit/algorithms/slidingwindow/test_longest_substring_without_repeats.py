"""Unit tests for :mod:`algorithms.slidingwindow.longestsubstringwithoutrepeats`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import random

import pytest

from algorithms.slidingwindow.longestsubstringwithoutrepeats import longest_substring_without_repeats

pytestmark = pytest.mark.unit


@pytest.mark.parametrize(
    ("text", "expected"),
    [
        ("abcabcbb", "abc"),
        ("bbbbb", "b"),
        ("pwwkew", "wke"),
        ("", ""),
        ("abba", "ab"),
        ("aab", "ab"),
        ("dvdf", "vdf"),
        ("aA", "aA"),  # case-sensitive
        ("a b c a", "a b"),  # the space is a character too
    ],
)
def test_examples(text: str, expected: str) -> None:
    assert longest_substring_without_repeats(text) == expected


def brute(s: str) -> str:
    best = ""
    for i in range(len(s)):
        for j in range(i + 1, len(s) + 1):
            if len(set(s[i:j])) == j - i and j - i > len(best):
                best = s[i:j]
    return best


def test_matches_leftmost_brute_force() -> None:
    rng = random.Random(4)
    for _ in range(300):
        s = "".join(rng.choice("abcd") for _ in range(rng.randint(0, 15)))
        assert longest_substring_without_repeats(s) == brute(s)
