"""Named regressions for rat in a maze.

The test name states the bug. If one of these fails, read its docstring before "fixing" the test.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.backtracking.ratinamaze import rat_in_maze

pytestmark = pytest.mark.regression


def test_rat_in_maze_can_move_up_and_left() -> None:
    """Allowing only D and R finds no path through this snake-shaped maze."""
    grid = [[1, 1, 1, 1], [0, 0, 0, 1], [1, 1, 1, 1], [1, 0, 0, 0], [1, 1, 1, 1]]
    assert rat_in_maze(grid) == ["RRRDDLLLDDRRR"]


def test_rat_in_maze_unmarks_cells_on_the_way_back() -> None:
    """Forgetting to unmark a cell loses paths: the open 3x3 grid has 12."""
    assert len(rat_in_maze([[1] * 3 for _ in range(3)])) == 12
