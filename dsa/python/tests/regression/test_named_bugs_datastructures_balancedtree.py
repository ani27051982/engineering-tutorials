"""Named regressions for the AVL and red-black trees.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from datastructures.balancedtree import AVLTree, RedBlackTree

pytestmark = pytest.mark.regression


def test_avl_remove_with_balanced_child_uses_single_rotation() -> None:
    """Insert 2,1,4,3,5 then remove 1: the right child has balance 0, so ONE left rotation."""
    tree: AVLTree[int] = AVLTree()
    for k in [2, 1, 4, 3, 5]:
        tree.insert(k)
    assert tree.remove(1)
    assert tree.preorder() == [4, 2, 3, 5]
    assert tree.validate() and tree.height() == 3


def test_avl_height_updated_after_rotation_bottom_up() -> None:
    """After a rotation the lower node's height must be updated first, or the root's is stale."""
    tree: AVLTree[int] = AVLTree()
    for k in range(1, 8):  # ascending input forces a rotation at almost every step
        tree.insert(k)
        assert tree.validate(), f"stale height after inserting {k}"
    assert tree.preorder() == [4, 2, 1, 3, 6, 5, 7]
    assert tree.height() == 3


def test_rb_delete_fixup_handles_nil_x_with_parent() -> None:
    """Deleting a black leaf leaves x = nil; the fix-up must reach the sibling through x's parent."""
    tree: RedBlackTree[int] = RedBlackTree()
    for k in [10, 5, 15, 1]:
        tree.insert(k)
    assert tree.preorder_colors() == [[10, "B"], [5, "B"], [1, "R"], [15, "B"]]
    assert tree.remove(15)  # black leaf: x is nil, the sibling 5 is found via x.parent
    assert tree.preorder_colors() == [[5, "B"], [1, "B"], [10, "B"]]  # far nephew red: case 4
    assert tree.validate() and tree.black_height() == 2
    assert tree.remove(1)  # black leaf again, sibling 10 has two nil children: case 2
    assert tree.preorder_colors() == [[5, "B"], [10, "R"]]
    assert tree.validate()


def test_rb_root_is_recoloured_black_after_insert_fixup() -> None:
    """The uncle-red case can paint the root red; the fix-up must end by blackening it."""
    tree: RedBlackTree[int] = RedBlackTree()
    for k in [10, 5, 15, 1]:  # inserting 1: uncle 15 is red, recolouring reaches the root
        tree.insert(k)
    assert tree.preorder_colors()[0] == [10, "B"]
    assert tree.validate()
