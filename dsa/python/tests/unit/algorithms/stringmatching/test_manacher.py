"""Unit tests for :mod:`algorithms.stringmatching.manacher`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import random

import pytest

from algorithms.stringmatching.manacher import manacher

pytestmark = pytest.mark.unit


@pytest.mark.parametrize(
    ("text", "expected"),
    [
        ("", ""),
        ("a", "a"),
        ("babad", "bab"),
        ("cbbd", "bb"),
        ("abc", "a"),
        ("forgeeksskeegfor", "geeksskeeg"),
        ("racecar", "racecar"),
        ("Aa", "A"),  # case-sensitive
        ("#a#", "#a#"),  # the transform's '#' in the input is fine
    ],
)
def test_manacher(text: str, expected: str) -> None:
    assert manacher(text) == expected


def brute(s: str) -> str:
    best = ""
    for i in range(len(s)):
        for j in range(i + 1, len(s) + 1):
            if s[i:j] == s[i:j][::-1] and j - i > len(best):
                best = s[i:j]
    return best


def test_matches_leftmost_brute_force() -> None:
    rng = random.Random(6)
    for _ in range(300):
        s = "".join(rng.choice("ab") for _ in range(rng.randint(0, 16)))
        assert manacher(s) == brute(s)
