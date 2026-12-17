"""Unit tests for :mod:`algorithms.graphordering.kosaraju`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.graphordering.kosaraju import kosaraju

pytestmark = pytest.mark.unit


def test_classic_three_components() -> None:
    edges = [[0, 1], [1, 2], [2, 0], [2, 3], [3, 4], [4, 5], [5, 3], [6, 5], [6, 7], [7, 6]]
    assert kosaraju(8, edges) == [[0, 1, 2], [3, 4, 5], [6, 7]]


def test_empty_graph_and_isolated_vertices() -> None:
    assert kosaraju(0, []) == []
    assert kosaraju(3, []) == [[0], [1], [2]]


def test_self_loop_does_not_merge() -> None:
    assert kosaraju(2, [[0, 0], [0, 1]]) == [[0], [1]]


def test_dag_has_only_singletons() -> None:
    assert kosaraju(4, [[0, 1], [0, 2], [1, 3], [2, 3]]) == [[0], [1], [2], [3]]


def test_two_cycles_joined_one_way_stay_separate() -> None:
    assert kosaraju(4, [[0, 1], [1, 0], [1, 2], [2, 3], [3, 2]]) == [[0, 1], [2, 3]]


def test_components_discovered_from_a_high_vertex() -> None:
    assert kosaraju(5, [[4, 3], [3, 4], [3, 0], [0, 1], [1, 0], [2, 1]]) == [[0, 1], [2], [3, 4]]


def test_long_cycle_does_not_hit_recursion_limit() -> None:
    n = 5000
    edges = [[v, (v + 1) % n] for v in range(n)]
    assert kosaraju(n, edges) == [list(range(n))]


def test_invalid_input_raises() -> None:
    with pytest.raises(ValueError):
        kosaraju(-1, [])
    with pytest.raises(IndexError):
        kosaraju(2, [[0, 2]])
