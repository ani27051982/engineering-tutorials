"""Unit tests for :mod:`algorithms.graphtraversal.cycledetection`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.graphtraversal.cycledetection import has_cycle

pytestmark = pytest.mark.unit


def test_empty_and_edgeless_graphs_have_no_cycle() -> None:
    assert has_cycle(0, [], directed=True) is False
    assert has_cycle(0, [], directed=False) is False
    assert has_cycle(3, [], directed=True) is False


@pytest.mark.parametrize("directed", [True, False])
def test_self_loop_is_a_cycle(directed: bool) -> None:
    assert has_cycle(2, [[1, 1]], directed) is True


def test_directed_triangle_is_a_cycle() -> None:
    assert has_cycle(3, [[0, 1], [1, 2], [2, 0]], directed=True) is True


def test_directed_diamond_is_acyclic() -> None:
    # Vertex 3 is reached twice, but via a BLACK (finished) vertex, not a back edge.
    assert has_cycle(4, [[0, 1], [0, 2], [1, 3], [2, 3]], directed=True) is False


def test_directed_two_way_edge_is_a_cycle() -> None:
    assert has_cycle(2, [[0, 1], [1, 0]], directed=True) is True


def test_directed_cycle_not_reachable_from_vertex_zero() -> None:
    assert has_cycle(4, [[0, 1], [2, 3], [3, 2]], directed=True) is True


def test_undirected_single_edge_is_not_a_cycle() -> None:
    assert has_cycle(2, [[0, 1]], directed=False) is False


def test_undirected_parallel_edges_form_a_cycle() -> None:
    assert has_cycle(2, [[0, 1], [1, 0]], directed=False) is True


def test_undirected_tree_and_forest_are_acyclic() -> None:
    assert has_cycle(6, [[0, 1], [0, 2], [1, 3], [4, 5]], directed=False) is False


def test_undirected_cycle_in_second_component() -> None:
    assert has_cycle(5, [[0, 1], [2, 3], [3, 4], [4, 2]], directed=False) is True


def test_weights_are_ignored() -> None:
    assert has_cycle(2, [[0, 1, -5], [1, 0, 7]], directed=True) is True


def test_long_path_does_not_hit_recursion_limit() -> None:
    path = [[v, v + 1] for v in range(5000)]
    assert has_cycle(5001, path, directed=True) is False
    assert has_cycle(5001, path + [[5000, 0]], directed=True) is True
    assert has_cycle(5001, path, directed=False) is False


def test_invalid_input_raises() -> None:
    with pytest.raises(ValueError):
        has_cycle(-1, [], directed=True)
    with pytest.raises(IndexError):
        has_cycle(2, [[0, 2]], directed=False)
