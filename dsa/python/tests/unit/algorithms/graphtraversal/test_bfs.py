"""Unit tests for :mod:`algorithms.graphtraversal.bfs`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.graphtraversal.bfs import bfs

pytestmark = pytest.mark.unit

TREE = [[0, 1], [0, 2], [1, 3], [1, 4], [2, 5]]
CYCLE = [[0, 1], [1, 2], [2, 3], [3, 4], [4, 0]]


def test_bfs_visits_by_distance() -> None:
    assert bfs(6, TREE, directed=False, source=0) == [0, 1, 2, 3, 4, 5]


def test_bfs_on_a_cycle_reaches_both_neighbours_first() -> None:
    assert bfs(5, CYCLE, directed=False, source=0) == [0, 1, 4, 2, 3]


def test_bfs_follows_edge_direction() -> None:
    assert bfs(3, [[1, 0], [1, 2]], directed=True, source=0) == [0]
    assert bfs(3, [[1, 0], [1, 2]], directed=True, source=1) == [1, 0, 2]


def test_bfs_only_reaches_connected_component() -> None:
    assert bfs(4, [[0, 1]], directed=False, source=3) == [3]


def test_bfs_invalid_source_raises() -> None:
    with pytest.raises(IndexError):
        bfs(2, [], directed=False, source=-1)
    with pytest.raises(IndexError):
        bfs(0, [], directed=False, source=0)
