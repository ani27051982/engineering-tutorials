"""Unit tests for :class:`datastructures.balancedtree.RedBlackTree` (CLRS).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import math
import random

import pytest

from datastructures.balancedtree import RedBlackTree

pytestmark = pytest.mark.unit


def test_empty_tree() -> None:
    tree: RedBlackTree[int] = RedBlackTree()
    assert tree.size() == 0 and tree.height() == 0 and tree.black_height() == 0
    assert tree.inorder() == [] and tree.preorder_colors() == [] and tree.validate()
    with pytest.raises(ValueError):
        tree.min()
    with pytest.raises(ValueError):
        tree.max()
    assert tree.remove(3) is False


def test_single_node_is_black() -> None:
    tree: RedBlackTree[int] = RedBlackTree()
    assert tree.insert(1) is True and tree.insert(1) is False
    assert tree.preorder_colors() == [[1, "B"]] and tree.black_height() == 1


@pytest.mark.parametrize("keys", [[1, 2, 3], [3, 2, 1], [1, 3, 2], [3, 1, 2]])
def test_insert_rotation_cases_give_black_root_red_children(keys: list[int]) -> None:
    tree: RedBlackTree[int] = RedBlackTree()
    for k in keys:
        tree.insert(k)
    assert tree.preorder_colors() == [[2, "B"], [1, "R"], [3, "R"]]


def test_ascending_inserts_known_shape() -> None:
    tree: RedBlackTree[int] = RedBlackTree()
    for k in range(1, 11):
        tree.insert(k)
    assert tree.preorder_colors() == [
        [4, "B"], [2, "B"], [1, "B"], [3, "B"], [6, "B"],
        [5, "B"], [8, "R"], [7, "B"], [9, "B"], [10, "R"],
    ]  # fmt: skip  (inserting 10 recolours all the way up to the root)
    assert tree.validate() and tree.black_height() == 3


def test_remove_node_with_two_children_uses_successor_colour() -> None:
    tree: RedBlackTree[int] = RedBlackTree()
    for k in range(1, 11):
        tree.insert(k)
    assert tree.remove(4)  # root: successor 5 moves up and turns black
    assert tree.preorder_colors()[0] == [5, "B"]
    assert tree.validate() and tree.inorder() == [1, 2, 3, 5, 6, 7, 8, 9, 10]


def test_remove_everything() -> None:
    tree: RedBlackTree[int] = RedBlackTree()
    keys = list(range(100))
    for k in keys:
        tree.insert(k)
    random.Random(2).shuffle(keys)
    for k in keys:
        assert tree.remove(k)
        assert tree.validate()
    assert tree.size() == 0 and tree.preorder_colors() == []


def test_random_operations_against_set() -> None:
    rng = random.Random(23)
    tree: RedBlackTree[int] = RedBlackTree()
    model: set[int] = set()
    for _ in range(3000):
        k = rng.randint(0, 300)
        if rng.random() < 0.55:
            assert tree.insert(k) is (k not in model)
            model.add(k)
        else:
            assert tree.remove(k) is (k in model)
            model.discard(k)
        assert tree.height() <= 2 * math.log2(len(model) + 1)
    assert tree.inorder() == sorted(model) and tree.validate()
    assert (tree.min(), tree.max()) == (min(model), max(model))
