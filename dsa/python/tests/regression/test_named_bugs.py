"""Named regressions: each test guards against one bug that is easy to reintroduce.

The test name states the bug. If one of these fails, read its docstring before
"fixing" the test.
"""

from __future__ import annotations

import sys

import pytest

from algorithms.graph import Graph
from algorithms.searching import binary_search
from algorithms.sorting import quick_sort
from datastructures.array import DynamicArray
from datastructures.binarysearchtree import BinarySearchTree
from datastructures.linkedlist import LinkedList
from datastructures.queue import Queue

pytestmark = pytest.mark.regression

# Bigger than CPython's default recursion limit (1000), so any accidental
# recursion proportional to n blows up here.
DEEP = max(10_000, sys.getrecursionlimit() * 5)
# Building a degenerate BST costs O(n^2) inserts, so use a smaller (still too
# deep to recurse) size there to keep the suite fast.
DEEP_TREE = sys.getrecursionlimit() * 3


def test_quick_sort_on_10000_sorted_elements_does_not_hit_recursion_limit() -> None:
    """A first/last-element pivot recurses n deep on sorted input (RecursionError)."""
    data = list(range(DEEP))
    assert quick_sort(data) == data
    assert quick_sort(data[::-1]) == data


def test_quick_sort_on_all_equal_keys_stays_fast_and_shallow() -> None:
    """A two-way partition degrades to O(n^2) and n-deep recursion on equal keys."""
    assert quick_sort([3] * DEEP) == [3] * DEEP


def test_queue_wrap_then_grow_keeps_fifo_order() -> None:
    """Growing by copying the raw buffer scrambles the order once head has wrapped."""
    q: Queue[int] = Queue()
    for i in range(1, 4):
        q.enqueue(i)
    q.dequeue()
    q.dequeue()
    for i in range(4, 9):
        q.enqueue(i)  # wraps, then forces a grow
    assert [q.dequeue() for _ in range(q.size())] == [3, 4, 5, 6, 7, 8]


def test_bst_remove_root_with_two_children_keeps_successor_subtree() -> None:
    """Removing a two-child root must splice out the successor and keep its right child."""
    tree = BinarySearchTree()
    for k in [50, 30, 70, 60, 80, 65]:
        tree.insert(k)
    assert tree.remove(50)
    assert tree.preorder() == [60, 30, 70, 65, 80]
    assert tree.size() == 5
    assert tree.contains(65)


def test_bst_degenerate_tree_does_not_hit_recursion_limit() -> None:
    """Recursive height/inorder on a sorted-insert BST (a path of n nodes) overflows the stack."""
    tree = BinarySearchTree()
    for k in range(DEEP_TREE):
        tree.insert(k)
    assert tree.height() == DEEP_TREE
    assert tree.inorder() == list(range(DEEP_TREE))
    assert tree.preorder() == list(range(DEEP_TREE))
    assert tree.remove(0) and tree.min() == 1


def test_dfs_on_long_path_does_not_hit_recursion_limit() -> None:
    """A literally recursive DFS raises RecursionError on a path longer than ~1000 vertices."""
    g = Graph(DEEP)
    for v in range(DEEP - 1):
        g.add_edge(v, v + 1)
    assert g.dfs(0) == list(range(DEEP))


def test_linked_list_tail_reset_after_pop_back_of_last_node() -> None:
    """Forgetting to clear tail when the list empties makes the next push_back vanish."""
    lst: LinkedList[int] = LinkedList()
    lst.push_back(1)
    lst.pop_back()
    lst.push_back(2)
    assert lst.to_list() == [2]
    assert lst.size() == 1


def test_dynamic_array_rejects_negative_index_instead_of_wrapping() -> None:
    """Delegating to Python list indexing would make get(-1) silently return the last item."""
    arr: DynamicArray[int] = DynamicArray()
    arr.push(1)
    with pytest.raises(IndexError):
        arr.get(-1)


def test_binary_search_returns_leftmost_not_any_duplicate() -> None:
    """A 'stop at the first mid that matches' search returns a middle copy."""
    assert binary_search([2] * 9 + [3], 2) == 0
