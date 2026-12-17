"""Unit tests for :mod:`algorithms.graphordering.topologicalsortkahn`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.graphordering.topologicalsortkahn import topological_sort_kahn

pytestmark = pytest.mark.unit


def test_topological_sort_respects_every_edge() -> None:
    edges = [[5, 2], [5, 0], [4, 0], [4, 1], [2, 3], [3, 1]]
    order = topological_sort_kahn(6, edges)
    assert order == [4, 5, 2, 0, 3, 1]
    position = {v: i for i, v in enumerate(order)}
    assert all(position[u] < position[v] for u, v in edges)


def test_topological_sort_cycle_returns_empty() -> None:
    assert topological_sort_kahn(3, [[0, 1], [1, 2], [2, 0]]) == []


def test_topological_sort_treats_edges_as_directed() -> None:
    # Ported from the old "requires a directed graph" check: the function now takes
    # no directed flag, so a single edge must never be read as the 2-cycle 0 <-> 1.
    assert topological_sort_kahn(2, [[0, 1]]) == [0, 1]
    assert topological_sort_kahn(2, [[1, 0]]) == [1, 0]


def test_topological_sort_ignores_weights() -> None:
    assert topological_sort_kahn(3, [[2, 0, 9], [0, 1, -4]]) == [2, 0, 1]


def test_topological_sort_empty_graph() -> None:
    assert topological_sort_kahn(0, []) == []


def test_topological_sort_invalid_vertex_raises() -> None:
    with pytest.raises(IndexError):
        topological_sort_kahn(2, [[0, 2]])
    with pytest.raises(ValueError):
        topological_sort_kahn(-1, [])
