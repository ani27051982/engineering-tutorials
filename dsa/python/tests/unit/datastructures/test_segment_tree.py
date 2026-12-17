"""Unit tests for :class:`datastructures.rangequery.SegmentTree`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import random

import pytest

from datastructures.rangequery import SegmentTree

pytestmark = pytest.mark.unit


def test_empty_tree_rejects_every_range() -> None:
    tree = SegmentTree([])
    assert tree.size() == 0 and tree.to_list() == []
    with pytest.raises(IndexError):
        tree.range_sum(0, 0)
    with pytest.raises(IndexError):
        tree.range_min(0, 0)
    with pytest.raises(IndexError):
        tree.update(0, 1)


@pytest.mark.parametrize(("left", "right"), [(-1, 2), (2, 1), (0, 5), (5, 5)])
def test_bad_ranges_raise(left: int, right: int) -> None:
    tree = SegmentTree([1, 2, 3, 4, 5])
    with pytest.raises(IndexError):
        tree.range_sum(left, right)
    with pytest.raises(IndexError):
        tree.range_min(left, right)


@pytest.mark.parametrize("index", [-1, 5])
def test_bad_index_raises(index: int) -> None:
    tree = SegmentTree([1, 2, 3, 4, 5])
    with pytest.raises(IndexError):
        tree.get(index)
    with pytest.raises(IndexError):
        tree.update(index, 0)
    assert tree.to_list() == [1, 2, 3, 4, 5]


def test_single_element() -> None:
    tree = SegmentTree([7])
    assert tree.range_sum(0, 0) == 7 and tree.range_min(0, 0) == 7
    tree.update(0, -2)
    assert tree.range_sum(0, 0) == -2 and tree.get(0) == -2


def test_queries_and_updates() -> None:
    tree = SegmentTree([5, 3, 8, 6, 1, 4])
    assert tree.range_sum(0, 5) == 27 and tree.range_min(0, 5) == 1
    assert tree.range_sum(1, 3) == 17 and tree.range_min(1, 3) == 3
    tree.update(4, 10)
    assert tree.range_min(0, 5) == 3 and tree.range_sum(3, 4) == 16
    assert tree.to_list() == [5, 3, 8, 6, 10, 4]


def test_random_against_brute_force() -> None:
    rng = random.Random(14)
    for n in range(1, 20):
        values = [rng.randint(-20, 20) for _ in range(n)]
        tree = SegmentTree(values)
        for _ in range(40):
            if rng.random() < 0.4:
                i, v = rng.randrange(n), rng.randint(-20, 20)
                tree.update(i, v)
                values[i] = v
            left = rng.randrange(n)
            right = rng.randrange(left, n)
            assert tree.range_sum(left, right) == sum(values[left : right + 1])
            assert tree.range_min(left, right) == min(values[left : right + 1])
