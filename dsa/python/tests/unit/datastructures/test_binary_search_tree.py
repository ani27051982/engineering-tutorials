"""Unit tests for :class:`datastructures.binarysearchtree.BinarySearchTree`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from datastructures.binarysearchtree import BinarySearchTree

pytestmark = pytest.mark.unit

#        50
#      /    \
#    30      70
#   /  \    /  \
#  20  40  60  80
#            \
#             65
KEYS = [50, 30, 70, 20, 40, 60, 80, 65]


def make(*keys: int) -> BinarySearchTree:
    tree = BinarySearchTree()
    for k in keys:
        tree.insert(k)
    return tree


def test_empty_tree() -> None:
    tree = BinarySearchTree()
    assert tree.size() == 0
    assert tree.height() == 0
    assert tree.inorder() == []
    assert tree.preorder() == []
    assert tree.contains(1) is False
    assert tree.remove(1) is False
    with pytest.raises(ValueError):
        tree.min()
    with pytest.raises(ValueError):
        tree.max()


def test_insert_rejects_duplicates() -> None:
    tree = make(5)
    assert tree.insert(5) is False
    assert tree.size() == 1


def test_traversals_min_max_height() -> None:
    tree = make(*KEYS)
    assert tree.inorder() == sorted(KEYS)
    assert tree.preorder() == [50, 30, 20, 40, 70, 60, 65, 80]
    assert (tree.min(), tree.max()) == (20, 80)
    assert tree.height() == 4
    assert list(tree) == sorted(KEYS)
    assert 65 in tree and 66 not in tree


def test_remove_leaf() -> None:
    tree = make(*KEYS)
    assert tree.remove(20)
    assert tree.preorder() == [50, 30, 40, 70, 60, 65, 80]


def test_remove_node_with_one_child() -> None:
    tree = make(*KEYS)
    assert tree.remove(60)  # 60 has only a right child (65)
    assert tree.preorder() == [50, 30, 20, 40, 70, 65, 80]


def test_remove_node_with_two_children_uses_successor() -> None:
    tree = make(*KEYS)
    assert tree.remove(70)  # successor is 80
    assert tree.preorder() == [50, 30, 20, 40, 80, 60, 65]


def test_remove_root_with_two_children() -> None:
    tree = make(*KEYS)
    assert tree.remove(50)  # successor is 60 (leftmost of the right subtree)
    assert tree.preorder() == [60, 30, 20, 40, 70, 65, 80]
    assert tree.size() == 7


def test_remove_root_until_empty() -> None:
    tree = make(*KEYS)
    for _ in KEYS:
        root = tree.preorder()[0]
        assert tree.remove(root)
        assert tree.inorder() == sorted(tree.inorder())
    assert tree.size() == 0
    assert tree.height() == 0


def test_sorted_inserts_degenerate_into_a_path() -> None:
    tree = make(*range(1, 7))
    assert tree.height() == 6
    assert tree.preorder() == [1, 2, 3, 4, 5, 6]
