"""Unit tests for :mod:`algorithms.shortestpath.bellmanford`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.shortestpath.bellmanford import bellman_ford

pytestmark = pytest.mark.unit


def test_negative_edge_without_cycle() -> None:
    edges = [[0, 1, 4], [0, 2, 5], [1, 2, -3], [2, 3, 2]]
    assert bellman_ford(4, edges, directed=True, source=0) == [0, 4, 1, 3]


def test_unreachable_is_none_and_minus_one_is_a_real_distance() -> None:
    assert bellman_ford(3, [[0, 1, -1]], directed=True, source=0) == [0, -1, None]


def test_edges_listed_backwards_need_several_rounds() -> None:
    edges = [[3, 4, 1], [2, 3, 1], [1, 2, 1], [0, 1, 1]]
    assert bellman_ford(5, edges, directed=True, source=0) == [0, 1, 2, 3, 4]


def test_missing_weight_defaults_to_one_and_undirected_works_both_ways() -> None:
    assert bellman_ford(3, [[0, 1], [1, 2, 5]], directed=False, source=2) == [6, 5, 0]


def test_reachable_negative_cycle_raises() -> None:
    with pytest.raises(ValueError):
        bellman_ford(3, [[0, 1, 1], [1, 2, -2], [2, 1, 1]], directed=True, source=0)


def test_unreachable_negative_cycle_is_ignored() -> None:
    edges = [[0, 1, 2], [2, 3, -5], [3, 2, 1]]
    assert bellman_ford(4, edges, directed=True, source=0) == [0, 2, None, None]


def test_undirected_negative_edge_is_a_negative_cycle() -> None:
    with pytest.raises(ValueError):
        bellman_ford(2, [[0, 1, -1]], directed=False, source=0)


def test_negative_self_loop_is_a_negative_cycle() -> None:
    with pytest.raises(ValueError):
        bellman_ford(2, [[0, 1, 1], [1, 1, -1]], directed=True, source=0)


def test_single_vertex() -> None:
    assert bellman_ford(1, [], directed=True, source=0) == [0]


def test_invalid_input_raises() -> None:
    with pytest.raises(ValueError):
        bellman_ford(-1, [], directed=True, source=0)
    with pytest.raises(IndexError):
        bellman_ford(2, [], directed=True, source=2)
    with pytest.raises(IndexError):
        bellman_ford(2, [[0, 2, 1]], directed=True, source=0)
    with pytest.raises(ValueError):
        bellman_ford(2, [[0]], directed=True, source=0)
