"""Unit tests for the functions in :mod:`datastructures.string.string_functions`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import random

import pytest

from datastructures.string import is_anagram, longest_common_prefix, reverse_words, rle_decode, rle_encode

pytestmark = pytest.mark.unit


@pytest.mark.parametrize(
    ("s", "expected"),
    [("", ""), ("one", "one"), ("the sky is blue", "blue is sky the"), ("  a  b  ", "b a"), ("a\tb c", "c a\tb")],
)
def test_reverse_words(s: str, expected: str) -> None:
    assert reverse_words(s) == expected


@pytest.mark.parametrize(
    ("a", "b", "expected"),
    [
        ("", "", True),
        ("listen", "silent", True),
        ("Listen", "silent", False),  # case-sensitive
        ("a b", "ab ", True),  # spaces count
        ("ab", "abb", False),
        ("aab", "abb", False),
    ],
)
def test_is_anagram(a: str, b: str, expected: bool) -> None:
    assert is_anagram(a, b) is expected


@pytest.mark.parametrize(("s", "expected"), [("", ""), ("a", "1a"), ("aaabcc", "3a1b2c"), ("a" * 12, "12a"), ("  ", "2 ")])
def test_rle_encode(s: str, expected: str) -> None:
    assert rle_encode(s) == expected


def test_rle_encode_rejects_digits() -> None:
    with pytest.raises(ValueError):
        rle_encode("ab3")


@pytest.mark.parametrize(("s", "expected"), [("", ""), ("3a1b2c", "aaabcc"), ("2a1a", "aaa"), ("10z", "z" * 10)])
def test_rle_decode(s: str, expected: str) -> None:
    assert rle_decode(s) == expected


@pytest.mark.parametrize("s", ["a", "3", "0a", "01a", "3a2", "a3", "3ab"])
def test_rle_decode_rejects_malformed(s: str) -> None:
    with pytest.raises(ValueError):
        rle_decode(s)


def test_rle_round_trip() -> None:
    rng = random.Random(1)
    for _ in range(200):
        text = "".join(rng.choice("ab -") * rng.randint(1, 12) for _ in range(rng.randint(0, 6)))
        assert rle_decode(rle_encode(text)) == text


@pytest.mark.parametrize(
    ("strings", "expected"),
    [
        ([], ""),
        (["alone"], "alone"),
        (["flower", "flow", "flight"], "fl"),
        (["dog", "racecar"], ""),
        (["abc", "abc"], "abc"),
        (["ab", ""], ""),
        (["Abc", "abc"], ""),
    ],
)
def test_longest_common_prefix(strings: list[str], expected: str) -> None:
    assert longest_common_prefix(strings) == expected
