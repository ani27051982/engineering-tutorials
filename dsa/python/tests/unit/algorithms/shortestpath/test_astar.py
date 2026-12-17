"""Unit tests for :mod:`algorithms.shortestpath.astar`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.shortestpath.astar import astar_grid

pytestmark = pytest.mark.unit


def test_open_grid_is_manhattan_distance() -> None:
    assert astar_grid(["....", "....", "...."], [0, 0], [2, 3]) == 5


def test_start_equals_goal() -> None:
    assert astar_grid(["."], [0, 0], [0, 0]) == 0


def test_detour_around_a_wall() -> None:
    grid = [
        "....",
        "###.",
        "....",
    ]
    assert astar_grid(grid, [0, 0], [2, 0]) == 8


def test_heuristic_pointing_into_a_dead_end_still_finds_shortest() -> None:
    grid = [
        "......",
        ".####.",
        ".#..#.",
        ".#..#.",
        "......",
    ]
    # The goal is 2 rows below the start (h = 2), but the wall forces a detour
    # down the side and in through the open bottom of the room: 10 moves.
    assert astar_grid(grid, [0, 2], [2, 2]) == 10
    assert astar_grid(grid, [0, 2], [4, 3]) == 9


def test_no_path_returns_minus_one() -> None:
    assert astar_grid([".#."], [0, 0], [0, 2]) == -1


def test_start_or_goal_on_a_wall_returns_minus_one() -> None:
    assert astar_grid(["#."], [0, 0], [0, 1]) == -1
    assert astar_grid([".#"], [0, 0], [0, 1]) == -1


@pytest.mark.parametrize(("start", "goal"), [([0, 3], [0, 0]), ([0, 0], [1, 0]), ([-1, 0], [0, 0])])
def test_cells_outside_the_grid_raise(start: list[int], goal: list[int]) -> None:
    with pytest.raises(IndexError):
        astar_grid(["..."], start, goal)


@pytest.mark.parametrize("grid", [[], [""], ["..", "."], [".x."]])
def test_malformed_grid_raises(grid: list[str]) -> None:
    with pytest.raises(ValueError):
        astar_grid(grid, [0, 0], [0, 0])
