"""Integration: AVL and red-black trees give the same in-order as the plain BST, under inserts and removes.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import random

import pytest

from datastructures.balancedtree import AVLTree, RedBlackTree
from datastructures.binarysearchtree import BinarySearchTree

pytestmark = pytest.mark.integration


@pytest.mark.parametrize("seed", range(5))
def test_three_search_trees_agree(seed: int) -> None:
    rng = random.Random(seed)
    bst = BinarySearchTree()
    avl: AVLTree[int] = AVLTree()
    rb: RedBlackTree[int] = RedBlackTree()
    for _ in range(600):
        key = rng.randint(0, 150)
        if rng.random() < 0.6:
            added = bst.insert(key)
            assert avl.insert(key) is added and rb.insert(key) is added
        else:
            removed = bst.remove(key)
            assert avl.remove(key) is removed and rb.remove(key) is removed
        assert avl.contains(key) is bst.contains(key) is rb.contains(key)
    assert avl.inorder() == bst.inorder() == rb.inorder()
    assert avl.size() == bst.size() == rb.size()
    if bst.size():
        assert (avl.min(), avl.max()) == (bst.min(), bst.max()) == (rb.min(), rb.max())
    assert avl.validate() and rb.validate()


def test_sorted_input_balanced_trees_stay_short_while_bst_degenerates() -> None:
    n = 500
    bst = BinarySearchTree()
    avl: AVLTree[int] = AVLTree()
    rb: RedBlackTree[int] = RedBlackTree()
    for key in range(n):
        bst.insert(key)
        avl.insert(key)
        rb.insert(key)
    assert bst.inorder() == avl.inorder() == rb.inorder() == list(range(n))
    assert bst.height() == n
    assert avl.height() <= 10 and rb.height() <= 2 * 9  # log2(501) < 9
