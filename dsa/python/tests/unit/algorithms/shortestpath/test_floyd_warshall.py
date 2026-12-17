"""Unit tests for :mod:`algorithms.shortestpath.floydwarshall`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.shortestpath.floydwarshall import floyd_warshall

pytestmark = pytest.mark.unit


def test_empty_graph() -> None:
    assert floyd_warshall(0, [], directed=True) == []


def test_classic_directed() -> None:
    edges = [[0, 1, 5], [0, 3, 10], [1, 2, 3], [2, 3, 1]]
    assert floyd_warshall(4, edges, directed=True) == [
        [0, 5, 8, 9],
        [None, 0, 3, 4],
        [None, None, 0, 1],
        [None, None, None, 0],
    ]


def test_undirected_is_symmetric() -> None:
    result = floyd_warshall(3, [[0, 1, 2], [1, 2]], directed=False)
    assert result == [[0, 2, 3], [2, 0, 1], [3, 1, 0]]


def test_parallel_edges_keep_cheapest_and_positive_self_loop_is_ignored() -> None:
    assert floyd_warshall(2, [[0, 1, 9], [0, 1, 4], [0, 0, 3]], directed=True) == [[0, 4], [None, 0]]


def test_negative_edges_without_cycle() -> None:
    assert floyd_warshall(3, [[0, 1, 4], [1, 2, -2], [0, 2, 5]], directed=True) == [
        [0, 4, 2],
        [None, 0, -2],
        [None, None, 0],
    ]


@pytest.mark.parametrize(
    ("edges", "directed"),
    [
        ([[0, 1, 1], [1, 0, -2]], True),
        ([[1, 1, -1]], True),
        ([[0, 1, -1]], False),
    ],
)
def test_negative_cycle_anywhere_raises(edges: list[list[int]], directed: bool) -> None:
    with pytest.raises(ValueError):
        floyd_warshall(3, edges, directed)


def test_invalid_input_raises() -> None:
    with pytest.raises(ValueError):
        floyd_warshall(-1, [], directed=True)
    with pytest.raises(IndexError):
        floyd_warshall(2, [[0, 2, 1]], directed=True)
