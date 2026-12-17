"""Named regressions for the binary tree (level-order build, iterative postorder, LCA).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from datastructures.binarytree import BinaryTree

pytestmark = pytest.mark.regression


def test_binary_tree_null_nodes_do_not_take_children() -> None:
    """In ``[1, None, 2, 3]`` the None gets no children, so 3 is the LEFT child of 2."""
    tree = BinaryTree([1, None, 2, 3])
    assert tree.level_order() == [[1], [2], [3]]
    assert tree.preorder() == [1, 2, 3] and tree.inorder() == [1, 3, 2]
    assert tree.to_level_order() == [1, None, 2, 3]


def test_postorder_iterative_visits_right_subtree_before_parent() -> None:
    """The parent is emitted only after its RIGHT subtree, not as soon as the left one is done."""
    tree = BinaryTree([1, 2, 3, 4, 5, None, 6, None, None, 7])
    assert tree.postorder() == [4, 7, 5, 2, 6, 3, 1]
    assert tree.postorder_iterative() == tree.postorder()


def test_lca_missing_value_is_error_not_the_other_node() -> None:
    """The textbook recursive LCA returns the node it found; a missing value must be an error."""
    tree = BinaryTree([3, 5, 1, 6, 2, 0, 8])
    assert tree.lca(6, 2) == 5 and tree.lca(5, 6) == 5 and tree.lca(6, 8) == 3
    with pytest.raises(KeyError):
        tree.lca(6, 99)
    with pytest.raises(KeyError):
        tree.lca(99, 6)
