"""Unit tests for :mod:`algorithms.searching.binarysearch`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import bisect

import pytest

from algorithms.searching.binarysearch import binary_search, lower_bound, search_rotated

pytestmark = pytest.mark.unit


@pytest.mark.parametrize(
    ("values", "target", "index"),
    [([], 1, -1), ([1], 1, 0), ([1, 3, 5], 3, 1), ([1, 3, 5], 4, -1), ([1, 3, 5], 0, -1), ([1, 3, 5], 9, -1)],
)
def test_binary_search(values: list[int], target: int, index: int) -> None:
    assert binary_search(values, target) == index


def test_binary_search_returns_leftmost_duplicate() -> None:
    assert binary_search([1, 2, 2, 2, 2, 2, 3], 2) == 1
    assert binary_search([5, 5, 5, 5], 5) == 0


def test_lower_bound_matches_bisect_left() -> None:
    values = [-4, -4, 0, 2, 2, 7, 10]
    for target in range(-6, 13):
        assert lower_bound(values, target) == bisect.bisect_left(values, target)


def test_binary_search_on_strings() -> None:
    words = ["ant", "bee", "cat", "dog"]
    assert binary_search(words, "cat") == 2
    assert binary_search(words, "cow") == -1


@pytest.mark.parametrize("rotation", range(7))
def test_search_rotated_finds_every_element(rotation: int) -> None:
    base = [0, 1, 2, 4, 5, 6, 7]
    rotated = base[rotation:] + base[:rotation]
    for i, value in enumerate(rotated):
        assert search_rotated(rotated, value) == i
    assert search_rotated(rotated, 3) == -1


def test_search_rotated_empty() -> None:
    assert search_rotated([], 1) == -1
