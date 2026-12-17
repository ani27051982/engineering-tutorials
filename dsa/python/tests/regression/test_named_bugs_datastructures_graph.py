"""Named regressions for the graph data structure (both representations).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from datastructures.graph import AdjacencyListGraph, AdjacencyMatrixGraph

pytestmark = pytest.mark.regression

GRAPH_TYPES = pytest.mark.parametrize(
    "graph_type", [AdjacencyListGraph, AdjacencyMatrixGraph], ids=["list", "matrix"]
)


@GRAPH_TYPES
def test_undirected_remove_edge_removes_both_directions(graph_type: type) -> None:
    """Removing u-v from an undirected graph must also remove v-u."""
    g = graph_type(3, False)
    g.add_edge(0, 1)
    assert g.remove_edge(1, 0)
    assert not g.has_edge(0, 1) and not g.has_edge(1, 0)
    assert g.neighbors(0) == [] and g.neighbors(1) == []
    assert g.edge_count() == 0 and g.edges() == []


@GRAPH_TYPES
def test_graph_rejects_parallel_edges_and_self_loops(graph_type: type) -> None:
    """A matrix cannot store parallel edges or a useful self-loop, so both types refuse them."""
    g = graph_type(3, True)
    assert g.add_edge(0, 1) is True
    assert g.add_edge(0, 1) is False
    with pytest.raises(ValueError):
        g.add_edge(2, 2)
    assert g.edge_count() == 1 and g.degree(0) == 1 and g.degree(2) == 0


@GRAPH_TYPES
def test_undirected_edges_listed_once(graph_type: type) -> None:
    """An undirected edge is stored twice internally but listed and counted once, as [min, max]."""
    g = graph_type(4, False)
    g.add_edge(3, 0)
    g.add_edge(2, 1)
    assert g.add_edge(0, 3) is False
    assert g.edges() == [[0, 3], [1, 2]]
    assert g.edge_count() == 2
