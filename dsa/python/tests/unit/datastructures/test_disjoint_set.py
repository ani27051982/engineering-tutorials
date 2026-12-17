"""Unit tests for :class:`datastructures.disjointset.DisjointSet`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import random

import pytest

from datastructures.disjointset import DisjointSet

pytestmark = pytest.mark.unit


def test_negative_size_raises() -> None:
    with pytest.raises(ValueError):
        DisjointSet(-1)


def test_empty_and_singletons() -> None:
    assert DisjointSet(0).groups() == [] and DisjointSet(0).count() == 0
    dsu = DisjointSet(3)
    assert dsu.count() == 3 and dsu.groups() == [[0], [1], [2]]
    assert [dsu.find(x) for x in range(3)] == [0, 1, 2]
    assert dsu.size_of(1) == 1 and not dsu.connected(0, 1)


@pytest.mark.parametrize("op", ["find", "size_of"])
@pytest.mark.parametrize("x", [-1, 3])
def test_out_of_range_single_raises(op: str, x: int) -> None:
    with pytest.raises(IndexError):
        getattr(DisjointSet(3), op)(x)


@pytest.mark.parametrize("op", ["union", "connected"])
def test_out_of_range_pair_raises(op: str) -> None:
    dsu = DisjointSet(3)
    with pytest.raises(IndexError):
        getattr(dsu, op)(0, 3)
    assert dsu.count() == 3


def test_union_merges_and_tracks_sizes() -> None:
    dsu = DisjointSet(6)
    assert dsu.union(0, 1) and dsu.union(2, 3) and dsu.union(1, 3)
    assert dsu.connected(0, 2) and not dsu.connected(0, 4)
    assert dsu.size_of(3) == 4 and dsu.count() == 3
    assert dsu.groups() == [[0, 1, 2, 3], [4], [5]]


def test_path_compression_points_nodes_at_root() -> None:
    dsu = DisjointSet(4)
    dsu.union(0, 1)
    dsu.union(2, 3)
    dsu.union(0, 2)  # 2's root (2) hangs under 0; 3 still points at 2
    assert dsu._parent[3] == 2
    assert dsu.find(3) == 0
    assert dsu._parent[3] == 0  # compressed


def test_random_unions_match_naive_labels() -> None:
    rng = random.Random(6)
    n = 60
    dsu = DisjointSet(n)
    label = list(range(n))
    for _ in range(80):
        a, b = rng.randrange(n), rng.randrange(n)
        merged = label[a] != label[b]
        assert dsu.union(a, b) is merged
        if merged:
            old, new = label[b], label[a]
            label = [new if x == old else x for x in label]
    for a in range(n):
        assert dsu.size_of(a) == label.count(label[a])
        for b in range(n):
            assert dsu.connected(a, b) is (label[a] == label[b])
    assert dsu.count() == len(set(label))
