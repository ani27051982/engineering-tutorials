"""Named regressions for the doubly and circular linked lists (one test per bug; the name states it).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from datastructures.linkedlist.circular_linked_list import CircularLinkedList
from datastructures.linkedlist.doubly_linked_list import DoublyLinkedList

pytestmark = pytest.mark.regression


def test_doubly_pop_last_node_clears_both_head_and_tail() -> None:
    """Popping the only node must null BOTH ends, or to_list_reverse still shows it."""
    for pop in ("pop_front", "pop_back"):
        lst: DoublyLinkedList[int] = DoublyLinkedList()
        lst.push_back(7)
        assert getattr(lst, pop)() == 7
        assert lst.to_list() == [] and lst.to_list_reverse() == []
        lst.push_front(8)  # a stale tail would make this node unreachable from the back
        assert lst.to_list_reverse() == [8]
        assert lst.peek_back() == 8


def test_doubly_insert_middle_fixes_both_back_links() -> None:
    """Insert in the middle must set ``after.prev = node``, or the backward walk skips the node."""
    lst: DoublyLinkedList[int] = DoublyLinkedList()
    for v in [1, 2, 4, 5]:
        lst.push_back(v)
    lst.insert(2, 3)
    assert lst.to_list() == [1, 2, 3, 4, 5]
    assert lst.to_list_reverse() == [5, 4, 3, 2, 1]
    lst.insert(3, 9)  # index in the back half: the walk starts at the tail
    assert lst.to_list_reverse() == [5, 4, 9, 3, 2, 1]


def test_doubly_reverse_swaps_head_and_tail() -> None:
    """Swapping prev/next on every node is not enough: head and tail must swap too."""
    lst: DoublyLinkedList[int] = DoublyLinkedList()
    for v in [1, 2, 3]:
        lst.push_back(v)
    lst.reverse()
    assert (lst.peek_front(), lst.peek_back()) == (3, 1)
    assert lst.to_list() == [3, 2, 1] and lst.to_list_reverse() == [1, 2, 3]
    lst.push_back(0)
    assert lst.to_list() == [3, 2, 1, 0]


def test_circular_remove_tail_moves_tail_back() -> None:
    """Removing the tail must make its predecessor the tail, or push_back links a detached node."""
    ring: CircularLinkedList[int] = CircularLinkedList()
    for v in [1, 2, 3]:
        ring.push_back(v)
    assert ring.remove(3)
    assert ring.peek_back() == 2
    ring.push_back(4)
    assert ring.to_list() == [1, 2, 4]
    assert ring.cycle(5) == [1, 2, 4, 1, 2]


def test_circular_single_node_points_to_itself() -> None:
    """One node is a ring of one; popping it must leave ``tail = None``."""
    ring: CircularLinkedList[str] = CircularLinkedList()
    ring.push_back("x")
    assert ring.cycle(3) == ["x", "x", "x"]
    assert ring.pop_front() == "x"
    assert ring.size() == 0 and ring.to_list() == [] and ring.cycle(3) == []
    with pytest.raises(IndexError):
        ring.peek_back()


def test_circular_rotate_uses_k_mod_size() -> None:
    """``rotate(13)`` on 5 elements is ``rotate(3)``; a huge k must not walk k steps."""
    ring: CircularLinkedList[int] = CircularLinkedList()
    for v in [1, 2, 3, 4, 5]:
        ring.push_back(v)
    ring.rotate(13)
    assert ring.to_list() == [4, 5, 1, 2, 3]
    ring.rotate(10**18)  # 10**18 % 5 == 0: instant no-op, not 10**18 steps
    assert ring.to_list() == [4, 5, 1, 2, 3]
