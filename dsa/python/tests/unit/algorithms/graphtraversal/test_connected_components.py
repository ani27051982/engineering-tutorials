"""Unit tests for :mod:`algorithms.graphtraversal.connectedcomponents`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.graphtraversal.connectedcomponents import connected_components

pytestmark = pytest.mark.unit


def test_empty_graph_has_no_components() -> None:
    assert connected_components(0, []) == []


def test_isolated_vertices_are_singletons() -> None:
    assert connected_components(3, []) == [[0], [1], [2]]


def test_components_are_sorted_and_ordered_by_smallest_vertex() -> None:
    edges = [[4, 2], [5, 0], [3, 1], [2, 6]]
    assert connected_components(7, edges) == [[0, 5], [1, 3], [2, 4, 6]]


def test_directed_looking_edges_are_treated_as_undirected() -> None:
    assert connected_components(3, [[2, 1], [1, 0]]) == [[0, 1, 2]]


def test_self_loops_and_parallel_edges() -> None:
    assert connected_components(3, [[1, 1], [0, 2], [2, 0]]) == [[0, 2], [1]]


def test_long_path_is_one_component() -> None:
    n = 5000
    assert connected_components(n, [[v, v + 1] for v in range(n - 1)]) == [list(range(n))]


def test_invalid_input_raises() -> None:
    with pytest.raises(ValueError):
        connected_components(-1, [])
    with pytest.raises(IndexError):
        connected_components(2, [[0, 5]])
