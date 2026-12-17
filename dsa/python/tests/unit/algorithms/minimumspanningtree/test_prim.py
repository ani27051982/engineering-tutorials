"""Unit tests for :mod:`algorithms.minimumspanningtree.prim`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.minimumspanningtree.prim import prim

pytestmark = pytest.mark.unit


def normalise(edges: list[list[int]]) -> list[list[int]]:
    """``[min, max, w]`` per edge, sorted, so orientation and order do not matter."""
    return sorted([min(u, v), max(u, v), w] for u, v, w in edges)


def test_classic_graph() -> None:
    edges = [[0, 1, 2], [0, 3, 6], [1, 2, 3], [1, 3, 8], [1, 4, 5], [2, 4, 7], [3, 4, 9]]
    result = prim(5, edges)
    assert normalise(result) == [[0, 1, 2], [0, 3, 6], [1, 2, 3], [1, 4, 5]]
    assert sum(w for _, _, w in result) == 16


def test_first_vertex_of_each_edge_is_already_in_the_tree() -> None:
    result = prim(4, [[3, 2, 1], [2, 1, 1], [1, 0, 1]])
    in_tree = {0}
    for u, v, _ in result:
        assert u in in_tree and v not in in_tree
        in_tree.add(v)


def test_parallel_edges_keep_the_cheapest() -> None:
    assert prim(2, [[0, 1, 9], [1, 0, 2], [0, 1, 5]]) == [[0, 1, 2]]


def test_cheapest_edge_found_late_replaces_a_stale_heap_entry() -> None:
    # 2 is first seen via 0-2 (10), later reached cheaply via 1-2 (1).
    result = prim(3, [[0, 2, 10], [0, 1, 1], [1, 2, 1]])
    assert normalise(result) == [[0, 1, 1], [1, 2, 1]]


def test_disconnected_graph_gives_a_forest() -> None:
    result = prim(5, [[0, 1, 4], [3, 4, 1]])
    assert normalise(result) == [[0, 1, 4], [3, 4, 1]]


def test_self_loop_ignored_and_negative_weights_allowed() -> None:
    assert normalise(prim(3, [[0, 0, -9], [0, 1, -2], [1, 2, -3]])) == [[0, 1, -2], [1, 2, -3]]


def test_empty_graphs() -> None:
    assert prim(0, []) == []
    assert prim(2, []) == []


def test_invalid_input_raises() -> None:
    with pytest.raises(ValueError):
        prim(-1, [])
    with pytest.raises(IndexError):
        prim(2, [[0, 2, 1]])
