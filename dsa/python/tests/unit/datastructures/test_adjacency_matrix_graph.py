"""Unit tests for :class:`datastructures.graph.AdjacencyMatrixGraph`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from datastructures.graph import AdjacencyMatrixGraph

pytestmark = pytest.mark.unit


def test_negative_vertex_count_raises() -> None:
    with pytest.raises(ValueError):
        AdjacencyMatrixGraph(-1)


def test_zero_vertices() -> None:
    g = AdjacencyMatrixGraph(0)
    assert g.vertex_count() == 0 and g.edge_count() == 0 and g.edges() == []
    with pytest.raises(IndexError):
        g.neighbors(0)


@pytest.mark.parametrize("op", ["add_edge", "remove_edge", "has_edge"])
@pytest.mark.parametrize(("u", "v"), [(-1, 0), (0, 3), (3, 3)])
def test_out_of_range_vertices_raise(op: str, u: int, v: int) -> None:
    g = AdjacencyMatrixGraph(3)
    with pytest.raises(IndexError):
        getattr(g, op)(u, v)


@pytest.mark.parametrize("op", ["neighbors", "degree", "in_degree"])
def test_out_of_range_single_vertex_raises(op: str) -> None:
    with pytest.raises(IndexError):
        getattr(AdjacencyMatrixGraph(2), op)(2)


def test_undirected_graph() -> None:
    g = AdjacencyMatrixGraph(5, directed=False)
    for u, v in [(0, 4), (0, 1), (3, 0), (1, 2)]:
        assert g.add_edge(u, v)
    assert g.neighbors(0) == [1, 3, 4]
    assert g.has_edge(4, 0) and not g.has_edge(4, 1)
    assert g.degree(0) == 3 and g.in_degree(0) == 3
    assert g.edges() == [[0, 1], [0, 3], [0, 4], [1, 2]]
    assert g.edge_count() == 4 and not g.is_directed()


def test_directed_graph() -> None:
    g = AdjacencyMatrixGraph(4, directed=True)
    for u, v in [(0, 1), (2, 1), (1, 0), (3, 1)]:
        g.add_edge(u, v)
    assert g.neighbors(1) == [0] and g.degree(1) == 1 and g.in_degree(1) == 3
    assert g.has_edge(0, 1) and g.has_edge(1, 0) and not g.has_edge(1, 2)
    assert g.edges() == [[0, 1], [1, 0], [2, 1], [3, 1]]
    assert g.remove_edge(0, 1) and not g.remove_edge(0, 1)
    assert g.has_edge(1, 0) and g.edge_count() == 3


def test_self_loop_raises_and_changes_nothing() -> None:
    g = AdjacencyMatrixGraph(2)
    with pytest.raises(ValueError):
        g.add_edge(1, 1)
    assert g.edge_count() == 0 and g.neighbors(1) == []


def test_matrix_stays_symmetric_for_undirected_graphs() -> None:
    g = AdjacencyMatrixGraph(4)
    g.add_edge(0, 2)
    g.add_edge(3, 1)
    g.remove_edge(2, 0)
    matrix = g._matrix
    assert all(matrix[u][v] == matrix[v][u] for u in range(4) for v in range(4))
    assert all(not matrix[u][u] for u in range(4))
