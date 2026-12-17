"""Unit tests for :mod:`algorithms.shortestpath.dijkstra`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.shortestpath.dijkstra import dijkstra

pytestmark = pytest.mark.unit


def test_dijkstra_prefers_cheaper_longer_path() -> None:
    edges = [[0, 1, 10], [0, 2, 1], [2, 1, 2], [1, 3, 1]]
    assert dijkstra(4, edges, directed=True, source=0) == [0, 3, 1, 4]


def test_dijkstra_marks_unreachable_with_minus_one() -> None:
    assert dijkstra(3, [[0, 1, 2]], directed=True, source=0) == [0, 2, -1]
    assert dijkstra(3, [[0, 1, 2]], directed=True, source=1) == [-1, 0, -1]


def test_dijkstra_undirected_edges_work_both_ways() -> None:
    assert dijkstra(3, [[0, 1, 2]], directed=False, source=1) == [2, 0, -1]


def test_dijkstra_missing_weight_defaults_to_one() -> None:
    assert dijkstra(3, [[0, 1], [1, 2]], directed=True, source=0) == [0, 1, 2]


def test_dijkstra_rejects_negative_weights() -> None:
    with pytest.raises(ValueError):
        dijkstra(2, [[0, 1, -1]], directed=True, source=0)


def test_dijkstra_invalid_source_raises() -> None:
    with pytest.raises(IndexError):
        dijkstra(2, [], directed=False, source=2)
