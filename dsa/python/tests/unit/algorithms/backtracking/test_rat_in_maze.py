"""Unit tests for :mod:`algorithms.backtracking.ratinamaze`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.backtracking.ratinamaze import rat_in_maze

pytestmark = pytest.mark.unit


def test_classic_4x4() -> None:
    grid = [[1, 0, 0, 0], [1, 1, 0, 1], [1, 1, 0, 0], [0, 1, 1, 1]]
    assert rat_in_maze(grid) == ["DDRDRR", "DRDDRR"]


def test_open_3x3_has_12_paths() -> None:
    paths = rat_in_maze([[1] * 3 for _ in range(3)])
    assert len(paths) == 12
    assert paths == sorted(paths)


@pytest.mark.parametrize(
    ("grid", "expected"),
    [
        ([[1]], [""]),
        ([[0]], []),
        ([[0, 1], [1, 1]], []),
        ([[1, 1], [1, 0]], []),
        ([[1, 1, 1]], ["RR"]),
        ([[1], [1]], ["D"]),
        ([[1, 1, 1, 1], [0, 0, 0, 1], [1, 1, 1, 1], [1, 0, 0, 0], [1, 1, 1, 1]], ["RRRDDLLLDDRRR"]),
    ],
)
def test_small_grids(grid: list[list[int]], expected: list[str]) -> None:
    assert rat_in_maze(grid) == expected


@pytest.mark.parametrize("grid", [[], [[]], [[1, 1], [1]], [[1, 2], [1, 1]], [[1, -1]]])
def test_rejects_bad_grids(grid: list[list[int]]) -> None:
    with pytest.raises(ValueError):
        rat_in_maze(grid)


def test_paths_are_simple() -> None:
    steps = {"D": (1, 0), "L": (0, -1), "R": (0, 1), "U": (-1, 0)}
    for path in rat_in_maze([[1] * 3 for _ in range(3)]):
        r = c = 0
        seen = {(0, 0)}
        for move in path:
            r, c = r + steps[move][0], c + steps[move][1]
            assert (r, c) not in seen
            seen.add((r, c))
        assert (r, c) == (2, 2)
