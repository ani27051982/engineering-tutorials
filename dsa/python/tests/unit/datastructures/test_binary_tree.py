"""Unit tests for :class:`datastructures.binarytree.BinaryTree`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import random

import pytest

from datastructures.binarytree import BinaryTree

pytestmark = pytest.mark.unit

#        1
#      /   \
#     2     3
#    / \     \
#   4   5     6
#      /
#     7
SAMPLE = [1, 2, 3, 4, 5, None, 6, None, None, 7]


def test_empty_tree() -> None:
    for level_order in ([], [None], [None, None, None]):
        tree: BinaryTree[int] = BinaryTree(level_order)
        assert tree.size() == 0 and tree.height() == 0
        assert tree.preorder() == tree.inorder() == tree.postorder() == []
        assert tree.level_order() == [] and tree.to_level_order() == []


@pytest.mark.parametrize("level_order", [[1, None, None, 5], [None, 1], [1, 2, None, None, None, None, 3]])
def test_values_without_parent_raise(level_order: list[int | None]) -> None:
    with pytest.raises(ValueError):
        BinaryTree(level_order)


def test_traversals_recursive_and_iterative() -> None:
    tree = BinaryTree(SAMPLE)
    assert tree.preorder() == tree.preorder_iterative() == [1, 2, 4, 5, 7, 3, 6]
    assert tree.inorder() == tree.inorder_iterative() == [4, 2, 7, 5, 1, 3, 6]
    assert tree.postorder() == tree.postorder_iterative() == [4, 7, 5, 2, 6, 3, 1]
    assert tree.level_order() == [[1], [2, 3], [4, 5, 6], [7]]
    assert tree.size() == 7 and tree.height() == 4


def test_to_level_order_round_trips_and_trims_trailing_nulls() -> None:
    assert BinaryTree(SAMPLE).to_level_order() == SAMPLE
    assert BinaryTree([1, 2, None, None, None]).to_level_order() == [1, 2]


def test_mirror() -> None:
    tree = BinaryTree(SAMPLE)
    tree.mirror()
    assert tree.level_order() == [[1], [3, 2], [6, 5, 4], [7]]
    assert tree.inorder() == [6, 3, 1, 5, 7, 2, 4]
    tree.mirror()
    assert tree.to_level_order() == SAMPLE


def test_lca() -> None:
    tree = BinaryTree(SAMPLE)
    assert tree.lca(4, 7) == 2
    assert tree.lca(7, 6) == 1
    assert tree.lca(5, 7) == 5  # a node is its own ancestor
    assert tree.lca(3, 3) == 3
    with pytest.raises(KeyError):
        tree.lca(4, 42)
    with pytest.raises(KeyError):
        BinaryTree([]).lca(1, 1)


def test_lca_with_duplicates_uses_first_preorder_occurrence() -> None:
    tree = BinaryTree([1, 2, 2, 3])  # the left 2 comes first in preorder
    assert tree.lca(2, 3) == 2
    assert tree.lca(3, 2) == 2


def test_deep_tree_iterative_operations() -> None:
    depth = 5000  # far beyond the recursion limit: iterative versions must cope
    level_order: list[int | None] = [0]
    for i in range(1, depth):
        level_order.extend([i, None])
    tree = BinaryTree(level_order)
    assert tree.height() == depth and tree.size() == depth
    assert tree.preorder_iterative() == list(range(depth))
    assert tree.inorder_iterative() == list(range(depth - 1, -1, -1))
    assert tree.postorder_iterative() == list(range(depth - 1, -1, -1))
    assert tree.lca(depth - 1, 10) == 10


def test_random_trees_iterative_equals_recursive() -> None:
    rng = random.Random(4)
    for _ in range(100):
        values: list[int | None] = [rng.randint(0, 9)] + [
            rng.randint(0, 9) if rng.random() < 0.7 else None for _ in range(rng.randint(0, 25))
        ]
        try:
            tree = BinaryTree(values)
        except ValueError:
            continue
        assert tree.preorder() == tree.preorder_iterative()
        assert tree.inorder() == tree.inorder_iterative()
        assert tree.postorder() == tree.postorder_iterative()
        assert BinaryTree(tree.to_level_order()).to_level_order() == tree.to_level_order()
