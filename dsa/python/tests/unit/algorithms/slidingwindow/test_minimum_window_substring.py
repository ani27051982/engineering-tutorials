"""Unit tests for :mod:`algorithms.slidingwindow.minimumwindowsubstring`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import random
from collections import Counter

import pytest

from algorithms.slidingwindow.minimumwindowsubstring import minimum_window_substring

pytestmark = pytest.mark.unit


@pytest.mark.parametrize(
    ("s", "t", "expected"),
    [
        ("ADOBECODEBANC", "ABC", "BANC"),
        ("a", "a", "a"),
        ("a", "aa", ""),
        ("aAbB", "ab", "aAb"),
        ("abc", "", ""),
        ("", "a", ""),
        ("abcabc", "cb", "bc"),  # leftmost of the shortest
        ("xyz", "q", ""),
    ],
)
def test_examples(s: str, t: str, expected: str) -> None:
    assert minimum_window_substring(s, t) == expected


def brute(s: str, t: str) -> str:
    if not t:
        return ""
    need = Counter(t)
    best = ""
    for i in range(len(s)):
        for j in range(i + 1, len(s) + 1):
            window = Counter(s[i:j])
            if all(window[ch] >= n for ch, n in need.items()) and (not best or j - i < len(best)):
                best = s[i:j]
    return best


def test_matches_leftmost_brute_force() -> None:
    rng = random.Random(8)
    for _ in range(300):
        s = "".join(rng.choice("abc") for _ in range(rng.randint(0, 12)))
        t = "".join(rng.choice("abc") for _ in range(rng.randint(0, 4)))
        assert minimum_window_substring(s, t) == brute(s, t)
