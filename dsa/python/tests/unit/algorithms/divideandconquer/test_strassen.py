"""Unit tests for :mod:`algorithms.divideandconquer.strassen`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import random

import pytest

from algorithms.divideandconquer.strassen import strassen

pytestmark = pytest.mark.unit


def naive(a: list[list[int]], b: list[list[int]]) -> list[list[int]]:
    return [[sum(a[i][k] * b[k][j] for k in range(len(b))) for j in range(len(b[0]))] for i in range(len(a))]


@pytest.mark.parametrize(
    ("a", "b", "expected"),
    [
        ([[3]], [[-4]], [[-12]]),
        ([[1, 2], [3, 4]], [[5, 6], [7, 8]], [[19, 22], [43, 50]]),
        ([[1, 2, 3], [4, 5, 6]], [[7, 8], [9, 10], [11, 12]], [[58, 64], [139, 154]]),
        ([[1, 2, 3]], [[1], [2], [3]], [[14]]),
        ([[1], [2]], [[3, 4]], [[3, 4], [6, 8]]),
    ],
)
def test_strassen(a: list[list[int]], b: list[list[int]], expected: list[list[int]]) -> None:
    assert strassen(a, b) == expected


@pytest.mark.parametrize(
    ("a", "b"),
    [([], [[1]]), ([[1]], []), ([[]], [[1]]), ([[1, 2], [3]], [[1], [2]]), ([[1, 2]], [[1, 2]])],
)
def test_rejects_bad_shapes(a: list[list[int]], b: list[list[int]]) -> None:
    with pytest.raises(ValueError):
        strassen(a, b)


def test_3x3_result_is_not_padded() -> None:
    identity = [[1, 0, 0], [0, 1, 0], [0, 0, 1]]
    m = [[1, 2, 3], [4, 5, 6], [7, 8, 9]]
    assert strassen(m, identity) == m


def test_random_rectangles_match_naive() -> None:
    rng = random.Random(17)
    for _ in range(40):
        r, k, c = rng.randint(1, 9), rng.randint(1, 9), rng.randint(1, 9)
        a = [[rng.randint(-9, 9) for _ in range(k)] for _ in range(r)]
        b = [[rng.randint(-9, 9) for _ in range(c)] for _ in range(k)]
        assert strassen(a, b) == naive(a, b)


def test_inputs_are_not_mutated() -> None:
    a, b = [[1, 2]], [[3], [4]]
    strassen(a, b)
    assert a == [[1, 2]] and b == [[3], [4]]
