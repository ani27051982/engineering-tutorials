"""Unit tests for :mod:`algorithms.graphtraversal.dfs`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.graphtraversal.dfs import dfs

pytestmark = pytest.mark.unit

TREE = [[0, 1], [0, 2], [1, 3], [1, 4], [2, 5]]
CYCLE = [[0, 1], [1, 2], [2, 3], [3, 4], [4, 0]]


def test_dfs_goes_deep_first() -> None:
    assert dfs(6, TREE, directed=False, source=0) == [0, 1, 3, 4, 2, 5]


def test_dfs_matches_recursive_definition_on_a_cycle() -> None:
    assert dfs(5, CYCLE, directed=False, source=0) == [0, 1, 2, 3, 4]


def test_dfs_only_reaches_connected_component() -> None:
    assert dfs(4, [[0, 1]], directed=False, source=0) == [0, 1]


def test_dfs_invalid_source_raises() -> None:
    with pytest.raises(IndexError):
        dfs(2, [], directed=False, source=5)
