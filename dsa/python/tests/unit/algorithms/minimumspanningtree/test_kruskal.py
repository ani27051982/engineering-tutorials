"""Unit tests for :mod:`algorithms.minimumspanningtree.kruskal`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.minimumspanningtree.kruskal import UnionFind, kruskal

pytestmark = pytest.mark.unit


def test_classic_graph_edges_in_acceptance_order() -> None:
    edges = [[0, 1, 2], [0, 3, 6], [1, 2, 3], [1, 3, 8], [1, 4, 5], [2, 4, 7], [3, 4, 9]]
    assert kruskal(5, edges) == [[0, 1, 2], [1, 2, 3], [1, 4, 5], [0, 3, 6]]


def test_ties_keep_input_order_and_orientation() -> None:
    edges = [[2, 1, 1], [1, 0, 1], [0, 2, 1]]
    assert kruskal(3, edges) == [[2, 1, 1], [1, 0, 1]]


def test_missing_weight_defaults_to_one() -> None:
    assert kruskal(3, [[0, 1], [1, 2, 0]]) == [[1, 2, 0], [0, 1, 1]]


def test_disconnected_graph_gives_a_forest() -> None:
    assert kruskal(5, [[0, 1, 4], [3, 4, 1]]) == [[3, 4, 1], [0, 1, 4]]


def test_negative_self_loop_is_never_chosen() -> None:
    assert kruskal(2, [[0, 0, -10], [0, 1, 3]]) == [[0, 1, 3]]


def test_empty_graphs() -> None:
    assert kruskal(0, []) == []
    assert kruskal(3, []) == []


def test_does_not_mutate_input() -> None:
    edges = [[1, 0, 2], [0, 2]]
    kruskal(3, edges)
    assert edges == [[1, 0, 2], [0, 2]]


def test_invalid_input_raises() -> None:
    with pytest.raises(ValueError):
        kruskal(-1, [])
    with pytest.raises(IndexError):
        kruskal(2, [[0, 2, 1]])


def test_union_find_merges_and_detects_same_set() -> None:
    sets = UnionFind(4)
    assert sets.union(0, 1) is True
    assert sets.union(2, 3) is True
    assert sets.union(1, 0) is False
    assert sets.find(0) == sets.find(1) != sets.find(2)
    assert sets.union(1, 3) is True
    assert len({sets.find(v) for v in range(4)}) == 1


def test_union_find_path_compression_flattens_chains() -> None:
    sets = UnionFind(1000)
    for v in range(999):
        sets.union(v, v + 1)
    root = sets.find(0)
    for v in range(1000):
        sets.find(v)
    # After one find per vertex every node points straight at the root.
    assert all(sets.parent[v] == root for v in range(1000))
    assert max(sets.rank) <= 10  # union by rank: height <= log2(n)
