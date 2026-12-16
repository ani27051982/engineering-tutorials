"""Unit tests for :mod:`algorithms.twopointers`."""

from __future__ import annotations

import pytest

from algorithms.twopointers import is_palindrome, max_area, pair_sum, remove_duplicates

pytestmark = pytest.mark.unit


@pytest.mark.parametrize(
    ("values", "target", "expected"),
    [([1, 2, 4, 7, 11, 15], 15, [2, 4]), ([1, 2, 3], 7, []), ([], 0, []), ([5], 10, []), ([-3, -1, 0, 2, 5], -1, [0, 3])],
)
def test_pair_sum(values: list[int], target: int, expected: list[int]) -> None:
    assert pair_sum(values, target) == expected


def test_pair_sum_uses_two_distinct_indexes() -> None:
    assert pair_sum([3], 6) == []
    assert pair_sum([3, 3], 6) == [0, 1]


def test_remove_duplicates_returns_new_list() -> None:
    values = [0, 0, 1, 1, 1, 2, 3, 3]
    assert remove_duplicates(values) == [0, 1, 2, 3]
    assert values == [0, 0, 1, 1, 1, 2, 3, 3]
    assert remove_duplicates([]) == []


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


@pytest.mark.parametrize(
    ("heights", "expected"),
    [([1, 8, 6, 2, 5, 4, 8, 3, 7], 49), ([1, 1], 1), ([4, 3, 2, 1, 4], 16), ([1, 2, 1], 2), ([2], 0), ([], 0)],
)
def test_max_area(heights: list[int], expected: int) -> None:
    assert max_area(heights) == expected
