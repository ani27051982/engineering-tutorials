"""Unit tests for :class:`datastructures.matrix.Matrix`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import random

import pytest

from datastructures.matrix import Matrix

pytestmark = pytest.mark.unit


@pytest.mark.parametrize("rows", [[[]], [[1, 2], [3]], [[1], []]])
def test_invalid_matrices_raise(rows: list[list[int]]) -> None:
    with pytest.raises(ValueError):
        Matrix(rows)


def test_empty_matrix() -> None:
    empty = Matrix([])
    assert empty.shape == (0, 0) and empty.to_rows() == []
    assert empty.add(empty).to_rows() == [] and empty.multiply(empty).to_rows() == []
    assert empty.transpose().to_rows() == [] and empty.rotate_clockwise().to_rows() == []
    assert empty.spiral_order() == [] and empty.search_sorted(1) == [-1, -1]


def test_input_is_copied() -> None:
    rows = [[1, 2]]
    m = Matrix(rows)
    rows[0][0] = 99
    m.to_rows()[0][1] = 99
    assert m.to_rows() == [[1, 2]]


def test_add_and_shape_mismatch() -> None:
    a = Matrix([[1, 2], [3, 4]])
    assert a.add(a).to_rows() == [[2, 4], [6, 8]]
    with pytest.raises(ValueError):
        a.add(Matrix([[1, 2]]))


def test_multiply_rectangular_and_identity() -> None:
    a = Matrix([[1, 2, 3]])
    b = Matrix([[4], [5], [6]])
    assert a.multiply(b).to_rows() == [[32]]
    assert b.multiply(a).to_rows() == [[4, 8, 12], [5, 10, 15], [6, 12, 18]]
    square = Matrix([[2, -1], [0, 3]])
    identity = Matrix([[1, 0], [0, 1]])
    assert square.multiply(identity) == square == identity.multiply(square)
    with pytest.raises(ValueError):
        a.multiply(a)


def test_transpose_and_rotate() -> None:
    m = Matrix([[1, 2, 3], [4, 5, 6]])
    assert m.transpose().to_rows() == [[1, 4], [2, 5], [3, 6]]
    assert m.rotate_clockwise().to_rows() == [[4, 1], [5, 2], [6, 3]]
    four_turns = m
    for _ in range(4):
        four_turns = four_turns.rotate_clockwise()
    assert four_turns == m


@pytest.mark.parametrize(
    ("rows", "expected"),
    [
        ([[1]], [1]),
        ([[1, 2, 3]], [1, 2, 3]),
        ([[1], [2], [3]], [1, 2, 3]),
        ([[1, 2], [3, 4]], [1, 2, 4, 3]),
        ([[1, 2, 3], [4, 5, 6], [7, 8, 9]], [1, 2, 3, 6, 9, 8, 7, 4, 5]),
    ],
)
def test_spiral_order(rows: list[list[int]], expected: list[int]) -> None:
    assert Matrix(rows).spiral_order() == expected


def test_spiral_visits_every_cell_once() -> None:
    for m in range(1, 7):
        for n in range(1, 7):
            rows = [[i * n + j for j in range(n)] for i in range(m)]
            assert sorted(Matrix(rows).spiral_order()) == list(range(m * n))


def test_search_sorted_finds_every_value() -> None:
    rows = [[1, 4, 7, 11], [2, 5, 8, 12], [3, 6, 9, 16]]
    m = Matrix(rows)
    for i, row in enumerate(rows):
        for j, value in enumerate(row):
            assert m.search_sorted(value) == [i, j]
    assert m.search_sorted(10) == [-1, -1] and m.search_sorted(0) == [-1, -1] and m.search_sorted(17) == [-1, -1]


def test_search_sorted_random_sorted_matrices() -> None:
    rng = random.Random(19)
    for _ in range(100):
        m, n = rng.randint(1, 6), rng.randint(1, 6)
        rows = [[0] * n for _ in range(m)]
        for i in range(m):
            for j in range(n):
                above = rows[i - 1][j] if i else 0
                left = rows[i][j - 1] if j else 0
                rows[i][j] = max(above, left) + rng.randint(0, 2)
        target = rng.randint(0, 20)
        found = Matrix(rows).search_sorted(target)
        present = any(target in row for row in rows)
        assert (found != [-1, -1]) is present
        if present:
            assert rows[found[0]][found[1]] == target
