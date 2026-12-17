"""Unit tests for :mod:`algorithms.searching.interpolationsearch`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import random

import pytest

from algorithms.searching.interpolationsearch import interpolation_search

pytestmark = pytest.mark.unit


def leftmost(items: list[int], target: int) -> int:
    """Brute-force reference: first index of target, or -1."""
    return items.index(target) if target in items else -1


def test_empty_list_returns_minus_one() -> None:
    assert interpolation_search([], 3) == -1


@pytest.mark.parametrize("target", [-1, 0, 1, 2, 3, 4, 5, 6])
def test_small_list_hits_and_misses(target: int) -> None:
    items = [0, 1, 1, 3, 5]
    assert interpolation_search(items, target) == leftmost(items, target)


def test_single_element() -> None:
    assert interpolation_search([4], 4) == 0
    assert interpolation_search([4], 3) == -1
    assert interpolation_search([4], 5) == -1


def test_returns_leftmost_of_a_long_run_of_duplicates() -> None:
    items = [1] + [5] * 30 + [9]
    assert interpolation_search(items, 5) == 1


def test_all_equal_values() -> None:
    assert interpolation_search([7] * 9, 7) == 0
    assert interpolation_search([7] * 9, 6) == -1
    assert interpolation_search([7] * 9, 8) == -1


def test_first_and_last_positions() -> None:
    items = list(range(0, 300, 3))
    assert interpolation_search(items, 0) == 0
    assert interpolation_search(items, 297) == 99


def test_does_not_mutate_input() -> None:
    items = [1, 2, 2, 3]
    interpolation_search(items, 2)
    assert items == [1, 2, 2, 3]


def test_random_sorted_lists_agree_with_brute_force() -> None:
    rng = random.Random(2024)  # seeded: failures are reproducible
    for _ in range(300):
        items = sorted(rng.randint(-20, 20) for _ in range(rng.randint(0, 40)))
        target = rng.randint(-22, 22)
        assert interpolation_search(items, target) == leftmost(items, target), (items, target)


def test_skewed_powers_of_two_still_correct() -> None:
    # Far from uniform: the probe lands badly, but the answer must still be right.
    powers = [2**i for i in range(21)]
    assert interpolation_search(powers, 1024) == 10
    assert interpolation_search(powers, 3) == -1


def test_huge_values_do_not_lose_precision() -> None:
    items = [-(10**15), 0, 10**15, 2 * 10**15]
    assert interpolation_search(items, 10**15) == 2
