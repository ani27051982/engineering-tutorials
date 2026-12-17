"""Unit tests for :mod:`algorithms.twopointers.validpalindrome`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.twopointers.validpalindrome import is_palindrome

pytestmark = pytest.mark.unit


@pytest.mark.parametrize(
    ("text", "expected"),
    [
        ("A man, a plan, a canal: Panama", True),
        ("race a car", False),
        ("", True),
        ("!!", True),
        ("No 'x' in Nixon", True),
        ("ab", False),
        ("0P", False),
        ("12321", True),
    ],
)
def test_is_palindrome(text: str, expected: bool) -> None:
    assert is_palindrome(text) is expected


def test_is_palindrome_ignores_non_ascii_letters() -> None:
    # 'é' is alphanumeric to Python but not ASCII, so it is skipped like punctuation.
    assert is_palindrome("aéa") is True
    assert is_palindrome("abé") is False
