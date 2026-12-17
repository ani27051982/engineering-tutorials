"""Unit tests for :mod:`algorithms.graphordering.topologicalsortdfs`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.graphordering.topologicalsortdfs import topological_sort_dfs

pytestmark = pytest.mark.unit


def test_course_schedule() -> None:
    edges = [[5, 2], [5, 0], [4, 0], [4, 1], [2, 3], [3, 1]]
    assert topological_sort_dfs(6, edges) == [5, 4, 2, 3, 1, 0]


def test_no_edges_gives_descending_ids() -> None:
    assert topological_sort_dfs(3, []) == [2, 1, 0]


def test_chain_is_reversed_post_order() -> None:
    assert topological_sort_dfs(4, [[0, 1], [1, 2], [2, 3]]) == [0, 1, 2, 3]


def test_empty_graph() -> None:
    assert topological_sort_dfs(0, []) == []


@pytest.mark.parametrize(
    "edges",
    [[[0, 1], [1, 0]], [[1, 1]], [[0, 1], [2, 3], [3, 2]]],
    ids=["two-cycle", "self-loop", "cycle not reachable from 0"],
)
def test_cycle_gives_empty_list(edges: list[list[int]]) -> None:
    assert topological_sort_dfs(4, edges) == []


def test_diamond_is_not_a_cycle() -> None:
    assert topological_sort_dfs(4, [[0, 1], [0, 2], [1, 3], [2, 3]]) == [0, 2, 1, 3]


def test_long_chain_does_not_hit_recursion_limit() -> None:
    n = 5000
    assert topological_sort_dfs(n, [[v, v + 1] for v in range(n - 1)]) == list(range(n))


def test_invalid_input_raises() -> None:
    with pytest.raises(ValueError):
        topological_sort_dfs(-1, [])
    with pytest.raises(IndexError):
        topological_sort_dfs(2, [[0, 2]])
