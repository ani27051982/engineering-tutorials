"""Unit tests for :class:`datastructures.rangequery.FenwickTree`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import itertools
import random

import pytest

from datastructures.rangequery import FenwickTree
from datastructures.rangequery.fenwick_tree import lowbit

pytestmark = pytest.mark.unit


def test_lowbit() -> None:
    assert [lowbit(i) for i in range(1, 13)] == [1, 2, 1, 4, 1, 2, 1, 8, 1, 2, 1, 4]


def test_empty_tree() -> None:
    tree = FenwickTree([])
    assert tree.size() == 0 and tree.to_list() == []
    with pytest.raises(IndexError):
        tree.prefix_sum(0)
    with pytest.raises(IndexError):
        tree.range_sum(0, 0)


@pytest.mark.parametrize("index", [-1, 4])
def test_bad_index_raises(index: int) -> None:
    tree = FenwickTree([1, 2, 3, 4])
    for op in (tree.prefix_sum, tree.get):
        with pytest.raises(IndexError):
            op(index)
    with pytest.raises(IndexError):
        tree.add(index, 1)
    with pytest.raises(IndexError):
        tree.update(index, 1)
    assert tree.to_list() == [1, 2, 3, 4]


@pytest.mark.parametrize(("left", "right"), [(-1, 0), (2, 1), (0, 4)])
def test_bad_range_raises(left: int, right: int) -> None:
    with pytest.raises(IndexError):
        FenwickTree([1, 2, 3, 4]).range_sum(left, right)


def test_build_matches_prefix_sums() -> None:
    values = [3, -1, 4, 1, -5, 9, 2]
    tree = FenwickTree(values)
    assert [tree.prefix_sum(i) for i in range(len(values))] == list(itertools.accumulate(values))


def test_add_and_update() -> None:
    tree = FenwickTree([1, 2, 3])
    tree.add(1, 5)
    assert tree.get(1) == 7 and tree.range_sum(0, 2) == 11
    tree.update(1, 0)
    tree.update(1, 0)  # assignment, so repeating it changes nothing
    assert tree.to_list() == [1, 0, 3] and tree.prefix_sum(2) == 4


def test_random_against_brute_force() -> None:
    rng = random.Random(15)
    for n in range(1, 20):
        values = [rng.randint(-20, 20) for _ in range(n)]
        tree = FenwickTree(values)
        for _ in range(40):
            i = rng.randrange(n)
            if rng.random() < 0.5:
                delta = rng.randint(-5, 5)
                tree.add(i, delta)
                values[i] += delta
            else:
                v = rng.randint(-20, 20)
                tree.update(i, v)
                values[i] = v
            left = rng.randrange(n)
            right = rng.randrange(left, n)
            assert tree.range_sum(left, right) == sum(values[left : right + 1])
            assert tree.prefix_sum(right) == sum(values[: right + 1])
