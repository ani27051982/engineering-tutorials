"""Unit tests for :mod:`algorithms.graphtraversal.bipartitecheck`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.graphtraversal.bipartitecheck import bipartite_coloring, is_bipartite

pytestmark = pytest.mark.unit


def test_empty_graph_is_bipartite_with_empty_colouring() -> None:
    assert is_bipartite(0, []) is True
    assert bipartite_coloring(0, []) == []


def test_even_cycle_is_bipartite() -> None:
    edges = [[0, 1], [1, 2], [2, 3], [3, 0]]
    assert is_bipartite(4, edges) is True
    assert bipartite_coloring(4, edges) == [0, 1, 0, 1]


def test_odd_cycle_is_not_bipartite() -> None:
    edges = [[0, 1], [1, 2], [2, 0]]
    assert is_bipartite(3, edges) is False
    assert bipartite_coloring(3, edges) == []


def test_self_loop_is_not_bipartite() -> None:
    assert is_bipartite(2, [[0, 1], [1, 1]]) is False


def test_each_component_starts_with_colour_zero() -> None:
    # Smallest vertex of every component is pinned to colour 0.
    assert bipartite_coloring(5, [[1, 2], [4, 3]]) == [0, 0, 1, 0, 1]


def test_colouring_is_canonical_regardless_of_edge_order() -> None:
    assert bipartite_coloring(3, [[2, 1], [1, 0]]) == bipartite_coloring(3, [[0, 1], [1, 2]]) == [0, 1, 0]


def test_odd_cycle_in_a_later_component_is_found() -> None:
    assert is_bipartite(5, [[0, 1], [2, 3], [3, 4], [4, 2]]) is False


def test_parallel_edges_are_fine() -> None:
    assert is_bipartite(2, [[0, 1], [0, 1]]) is True


def test_invalid_input_raises() -> None:
    with pytest.raises(ValueError):
        is_bipartite(-2, [])
    with pytest.raises(IndexError):
        bipartite_coloring(2, [[0, 3]])
