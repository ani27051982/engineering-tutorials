"""Unit tests for :mod:`algorithms.divideandconquer.closestpair`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import itertools
import random

import pytest

from algorithms.divideandconquer.closestpair import closest_pair

pytestmark = pytest.mark.unit


def brute(points: list[list[int]]) -> int:
    return min((p[0] - q[0]) ** 2 + (p[1] - q[1]) ** 2 for p, q in itertools.combinations(points, 2))


@pytest.mark.parametrize(
    ("points", "expected"),
    [
        ([[0, 0], [3, 4]], 25),
        ([[0, 0], [10, 10], [1, 1], [5, 5]], 2),
        ([[1, 1], [1, 1]], 0),
        ([[0, 0], [0, 5], [0, 9], [0, 11]], 4),  # all on one vertical line
        ([[-1000, -1000], [1000, 1000]], 8_000_000),
    ],
)
def test_closest_pair(points: list[list[int]], expected: int) -> None:
    assert closest_pair(points) == expected


def test_pair_straddling_the_split_is_found() -> None:
    points = [[0, 0], [1, 100], [2, 200], [3, 300], [10, 50], [11, 50], [20, 0], [21, 100], [22, 200]]
    assert closest_pair(points) == brute(points) == 1


@pytest.mark.parametrize("points", [[], [[1, 2]]])
def test_rejects_fewer_than_two_points(points: list[list[int]]) -> None:
    with pytest.raises(ValueError):
        closest_pair(points)


def test_matches_brute_force_on_random_points() -> None:
    rng = random.Random(3)
    for _ in range(200):
        points = [[rng.randint(-30, 30), rng.randint(-30, 30)] for _ in range(rng.randint(2, 50))]
        assert closest_pair(points) == brute(points)


def test_input_is_not_mutated() -> None:
    points = [[5, 5], [0, 0], [1, 1]]
    closest_pair(points)
    assert points == [[5, 5], [0, 0], [1, 1]]
