"""Unit tests for :mod:`algorithms.graphutil` (ported from the old ``Graph`` class tests).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.graphutil import build_adjacency, check_vertex

pytestmark = pytest.mark.unit


def test_undirected_edge_appears_in_both_lists_in_insertion_order() -> None:
    adjacency = build_adjacency(3, [[0, 2], [0, 1, 5]], directed=False)
    assert adjacency[0] == [(2, 1), (1, 5)]
    assert adjacency[1] == [(0, 5)]
    assert adjacency[2] == [(0, 1)]


def test_directed_edge_is_one_way() -> None:
    adjacency = build_adjacency(2, [[0, 1]], directed=True)
    assert adjacency[0] == [(1, 1)]
    assert adjacency[1] == []


def test_accepts_tuples_as_edges() -> None:
    assert build_adjacency(2, [(0, 1, 7)], directed=True) == [[(1, 7)], []]


def test_invalid_vertices_raise() -> None:
    with pytest.raises(IndexError):
        build_adjacency(2, [[0, 2]], directed=False)
    with pytest.raises(IndexError):
        build_adjacency(2, [[-1, 0]], directed=True)
    with pytest.raises(IndexError):
        check_vertex(2, 2)
    with pytest.raises(ValueError):
        build_adjacency(-1, [], directed=False)


def test_malformed_edges_raise() -> None:
    with pytest.raises(ValueError):
        build_adjacency(2, [[0]], directed=False)
    with pytest.raises(ValueError):
        build_adjacency(2, [[0, 1, 1, 1]], directed=False)


def test_empty_graph() -> None:
    assert build_adjacency(0, [], directed=True) == []
