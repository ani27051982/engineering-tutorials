"""Unit tests for :class:`algorithms.graph.Graph`."""

from __future__ import annotations

from collections.abc import Sequence

import pytest

from algorithms.graph import Graph

pytestmark = pytest.mark.unit


def build(n: int, edges: Sequence[tuple[int, ...]], directed: bool = False) -> Graph:
    g = Graph(n, directed)
    for edge in edges:
        g.add_edge(*edge)
    return g


def test_undirected_edge_appears_in_both_lists_in_insertion_order() -> None:
    g = build(3, [(0, 2), (0, 1, 5)])
    assert g.neighbors(0) == [(2, 1), (1, 5)]
    assert g.neighbors(1) == [(0, 5)]
    assert g.neighbors(2) == [(0, 1)]


def test_directed_edge_is_one_way() -> None:
    g = build(2, [(0, 1)], directed=True)
    assert g.neighbors(0) == [(1, 1)]
    assert g.neighbors(1) == []


def test_bfs_visits_by_distance() -> None:
    g = build(6, [(0, 1), (0, 2), (1, 3), (1, 4), (2, 5)])
    assert g.bfs(0) == [0, 1, 2, 3, 4, 5]


def test_dfs_goes_deep_first() -> None:
    g = build(6, [(0, 1), (0, 2), (1, 3), (1, 4), (2, 5)])
    assert g.dfs(0) == [0, 1, 3, 4, 2, 5]


def test_dfs_matches_recursive_definition_on_a_cycle() -> None:
    g = build(5, [(0, 1), (1, 2), (2, 3), (3, 4), (4, 0)])
    assert g.dfs(0) == [0, 1, 2, 3, 4]
    assert g.bfs(0) == [0, 1, 4, 2, 3]


def test_traversals_only_reach_connected_component() -> None:
    g = build(4, [(0, 1)])
    assert g.bfs(3) == [3]
    assert g.dfs(0) == [0, 1]


def test_dijkstra_prefers_cheaper_longer_path() -> None:
    g = build(4, [(0, 1, 10), (0, 2, 1), (2, 1, 2), (1, 3, 1)], directed=True)
    assert g.dijkstra(0) == [0, 3, 1, 4]


def test_dijkstra_marks_unreachable_with_minus_one() -> None:
    g = build(3, [(0, 1, 2)], directed=True)
    assert g.dijkstra(0) == [0, 2, -1]
    assert g.dijkstra(1) == [-1, 0, -1]


def test_dijkstra_rejects_negative_weights() -> None:
    g = build(2, [(0, 1, -1)], directed=True)
    with pytest.raises(ValueError):
        g.dijkstra(0)


def test_topological_sort_respects_every_edge() -> None:
    edges = [(5, 2), (5, 0), (4, 0), (4, 1), (2, 3), (3, 1)]
    g = build(6, edges, directed=True)
    order = g.topological_sort()
    assert order == [4, 5, 2, 0, 3, 1]
    position = {v: i for i, v in enumerate(order)}
    assert all(position[u] < position[v] for u, v in edges)


def test_topological_sort_cycle_returns_empty() -> None:
    g = build(3, [(0, 1), (1, 2), (2, 0)], directed=True)
    assert g.topological_sort() == []


def test_topological_sort_requires_directed_graph() -> None:
    with pytest.raises(ValueError):
        Graph(2).topological_sort()


def test_invalid_vertices_raise() -> None:
    g = Graph(2)
    with pytest.raises(IndexError):
        g.add_edge(0, 2)
    with pytest.raises(IndexError):
        g.bfs(-1)
    with pytest.raises(IndexError):
        g.dfs(5)
    with pytest.raises(IndexError):
        g.dijkstra(2)
    with pytest.raises(ValueError):
        Graph(-1)


def test_empty_graph() -> None:
    g = Graph(0, directed=True)
    assert g.vertex_count == 0
    assert g.topological_sort() == []
