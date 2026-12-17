"""Unit tests for :mod:`algorithms.divideandconquer.mergesort`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import itertools

import pytest

from algorithms.divideandconquer.mergesort import merge_sort_count_inversions
from tests.support import SORT_EDGE_CASES, random_int_lists

pytestmark = pytest.mark.unit


def brute_inversions(items: list[int]) -> int:
    return sum(1 for a, b in itertools.combinations(items, 2) if a > b)


@pytest.mark.parametrize(
    ("items", "inversions"),
    [([], 0), ([1], 0), ([2, 4, 1, 3, 5], 3), ([5, 4, 3, 2, 1], 10), ([2, 2, 2, 2], 0), ([1, 2, 3], 0), ([3, 1, 3, 1], 3)],
)
def test_known_counts(items: list[int], inversions: int) -> None:
    result = merge_sort_count_inversions(items)
    assert result == {"sorted": sorted(items), "inversions": inversions}


@pytest.mark.parametrize("items", SORT_EDGE_CASES + random_int_lists(seed=31, count=30, max_len=40))
def test_matches_brute_force(items: list[int]) -> None:
    result = merge_sort_count_inversions(items)
    assert result["sorted"] == sorted(items)
    assert result["inversions"] == brute_inversions(items)


def test_input_is_not_mutated() -> None:
    items = [3, 1, 2]
    merge_sort_count_inversions(items)
    assert items == [3, 1, 2]


def test_reversed_large_input_counts_n_choose_2() -> None:
    n = 20_000
    assert merge_sort_count_inversions(list(range(n, 0, -1)))["inversions"] == n * (n - 1) // 2
