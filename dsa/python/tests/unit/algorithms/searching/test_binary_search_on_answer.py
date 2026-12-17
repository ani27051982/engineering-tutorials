"""Unit tests for :mod:`algorithms.searching.binarysearchonanswer`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import math
import random

import pytest

from algorithms.searching.binarysearchonanswer import integer_sqrt, min_eating_speed, ship_within_days

pytestmark = pytest.mark.unit


@pytest.mark.parametrize("n", [0, 1, 2, 3, 4, 8, 9, 15, 16, 17, 99, 100, 10**12, 10**12 - 1, 2**53 - 1])
def test_integer_sqrt(n: int) -> None:
    assert integer_sqrt(n) == math.isqrt(n)


def test_integer_sqrt_rejects_negative() -> None:
    with pytest.raises(ValueError):
        integer_sqrt(-1)


def brute_ship(weights: list[int], days: int) -> int:
    """Smallest capacity found by trying every capacity upward."""
    capacity = max(weights)
    while True:
        used, load = 1, 0
        for w in weights:
            if load + w > capacity:
                used, load = used + 1, 0
            load += w
        if used <= days:
            return capacity
        capacity += 1


def test_ship_within_days_classic_example() -> None:
    assert ship_within_days([1, 2, 3, 4, 5, 6, 7, 8, 9, 10], 5) == 15


def test_ship_within_days_bounds() -> None:
    assert ship_within_days([3, 2, 2, 4, 1, 4], 6) == 4  # one per day: the heaviest package
    assert ship_within_days([3, 2, 2, 4, 1, 4], 1) == 16  # one day: everything at once
    assert ship_within_days([7], 3) == 7


@pytest.mark.parametrize(("weights", "days"), [([], 1), ([1, 0, 2], 2), ([1, -2], 2), ([1, 2], 0)])
def test_ship_within_days_rejects_bad_input(weights: list[int], days: int) -> None:
    with pytest.raises(ValueError):
        ship_within_days(weights, days)


def test_ship_within_days_agrees_with_brute_force() -> None:
    rng = random.Random(5)  # seeded: failures are reproducible
    for _ in range(100):
        weights = [rng.randint(1, 20) for _ in range(rng.randint(1, 12))]
        days = rng.randint(1, len(weights) + 2)
        assert ship_within_days(weights, days) == brute_ship(weights, days), (weights, days)


def brute_koko(piles: list[int], h: int) -> int:
    """Smallest speed found by trying every speed upward."""
    speed = 1
    while sum(math.ceil(p / speed) for p in piles) > h:
        speed += 1
    return speed


def test_min_eating_speed_classic_examples() -> None:
    assert min_eating_speed([3, 6, 7, 11], 8) == 4
    assert min_eating_speed([30, 11, 23, 4, 20], 5) == 30
    assert min_eating_speed([30, 11, 23, 4, 20], 6) == 23


def test_min_eating_speed_huge_pile_stays_exact() -> None:
    # Integer ceil: with h = 2 a pile of 10**18 + 1 needs speed 5 * 10**17 + 1.
    assert min_eating_speed([10**18 + 1], 2) == 5 * 10**17 + 1


@pytest.mark.parametrize(("piles", "h"), [([], 3), ([1, 0], 3), ([-1], 3), ([1, 2, 3], 2)])
def test_min_eating_speed_rejects_bad_input(piles: list[int], h: int) -> None:
    with pytest.raises(ValueError):
        min_eating_speed(piles, h)


def test_min_eating_speed_agrees_with_brute_force() -> None:
    rng = random.Random(6)  # seeded: failures are reproducible
    for _ in range(100):
        piles = [rng.randint(1, 30) for _ in range(rng.randint(1, 8))]
        h = rng.randint(len(piles), 3 * len(piles) + 5)
        assert min_eating_speed(piles, h) == brute_koko(piles, h), (piles, h)
