"""Unit tests for :class:`datastructures.balancedtree.AVLTree`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import math
import random

import pytest

from datastructures.balancedtree import AVLTree

pytestmark = pytest.mark.unit


def avl_height_bound(n: int) -> float:
    return 1.4405 * math.log2(n + 2) - 0.3277


def test_empty_tree() -> None:
    tree: AVLTree[int] = AVLTree()
    assert tree.size() == 0 and tree.height() == 0 and tree.inorder() == [] and tree.validate()
    with pytest.raises(ValueError):
        tree.min()
    with pytest.raises(ValueError):
        tree.max()
    assert tree.remove(1) is False and tree.contains(1) is False


def test_duplicates_rejected() -> None:
    tree: AVLTree[int] = AVLTree()
    assert tree.insert(5) is True and tree.insert(5) is False
    assert tree.size() == 1


@pytest.mark.parametrize(
    ("keys", "preorder"),
    [
        ([3, 2, 1], [2, 1, 3]),  # left-left: single right rotation
        ([1, 2, 3], [2, 1, 3]),  # right-right: single left rotation
        ([3, 1, 2], [2, 1, 3]),  # left-right: double rotation
        ([1, 3, 2], [2, 1, 3]),  # right-left: double rotation
    ],
)
def test_four_insert_rotation_cases(keys: list[int], preorder: list[int]) -> None:
    tree: AVLTree[int] = AVLTree()
    for k in keys:
        tree.insert(k)
    assert tree.preorder() == preorder and tree.validate()


def test_remove_leaf_one_child_and_two_children() -> None:
    tree: AVLTree[int] = AVLTree()
    for k in [50, 30, 70, 20, 40, 60, 80, 35]:
        tree.insert(k)
    assert tree.remove(20)  # leaf
    assert tree.remove(40)  # one child (35)
    assert tree.remove(50)  # two children: successor 60
    assert tree.inorder() == [30, 35, 60, 70, 80]
    assert tree.preorder()[0] == 60 and tree.validate()
    assert (tree.min(), tree.max()) == (30, 80)


def test_sorted_inserts_stay_logarithmic() -> None:
    tree: AVLTree[int] = AVLTree()
    n = 4096
    for k in range(n):
        tree.insert(k)
    assert tree.height() < avl_height_bound(n)
    assert tree.height() == 13 and tree.validate()


def test_random_operations_against_set() -> None:
    rng = random.Random(17)
    tree: AVLTree[int] = AVLTree()
    model: set[int] = set()
    for _ in range(3000):
        k = rng.randint(0, 300)
        if rng.random() < 0.55:
            assert tree.insert(k) is (k not in model)
            model.add(k)
        else:
            assert tree.remove(k) is (k in model)
            model.discard(k)
        assert tree.height() < avl_height_bound(len(model)) or not model
    assert tree.inorder() == sorted(model) and tree.size() == len(model) and tree.validate()
