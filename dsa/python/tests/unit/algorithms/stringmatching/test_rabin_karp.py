"""Unit tests for :mod:`algorithms.stringmatching.rabinkarp`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.stringmatching.rabinkarp import MOD, rabin_karp_hash, rabin_karp_search

pytestmark = pytest.mark.unit


def test_hash_definition() -> None:
    assert rabin_karp_hash("") == 0
    assert rabin_karp_hash("a") == 97
    assert rabin_karp_hash("ab") == 97 * 256 + 98
    long_text = "the quick brown fox"
    expected = 0
    for ch in long_text:
        expected = (expected * 256 + ord(ch)) % MOD
    assert rabin_karp_hash(long_text) == expected
    assert 0 <= rabin_karp_hash("~" * 100) < MOD


@pytest.mark.parametrize(
    ("text", "pattern", "expected"),
    [
        ("abracadabra", "abra", [0, 7]),
        ("aaaa", "aa", [0, 1, 2]),
        ("abc", "abcd", []),
        ("abc", "abc", [0]),
        ("abc", "c", [2]),
        ("", "x", []),
    ],
)
def test_rabin_karp_search(text: str, pattern: str, expected: list[int]) -> None:
    assert rabin_karp_search(text, pattern) == expected


def test_hash_collision_is_not_reported_as_a_match() -> None:
    # Two different 6-letter strings with the same hash (found by a birthday search).
    pattern, impostor = "fclvln", "zzkxbm"
    assert rabin_karp_hash(pattern) == rabin_karp_hash(impostor)
    text = impostor + "-" + pattern + "-" + impostor
    assert rabin_karp_search(text, pattern) == [7]


def test_empty_pattern_is_an_error() -> None:
    with pytest.raises(ValueError):
        rabin_karp_search("abc", "")
