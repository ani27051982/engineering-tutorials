"""Unit tests for :class:`datastructures.linkedlist.LinkedList`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from datastructures.linkedlist import LinkedList

pytestmark = pytest.mark.unit


def make(*values: int) -> LinkedList[int]:
    lst: LinkedList[int] = LinkedList()
    for v in values:
        lst.push_back(v)
    return lst


def test_empty_list() -> None:
    lst: LinkedList[int] = LinkedList()
    assert lst.size() == 0
    assert lst.to_list() == []
    for op in (lst.pop_front, lst.pop_back, lst.peek_front):
        with pytest.raises(IndexError):
            op()


def test_push_front_and_back() -> None:
    lst = make(2)
    lst.push_front(1)
    lst.push_back(3)
    assert lst.to_list() == [1, 2, 3]
    assert lst.peek_front() == 1
    assert len(lst) == 3


def test_pop_front_and_back() -> None:
    lst = make(1, 2, 3)
    assert lst.pop_front() == 1
    assert lst.pop_back() == 3
    assert lst.to_list() == [2]


def test_tail_is_reset_after_popping_last_element() -> None:
    lst = make(1)
    lst.pop_back()
    lst.push_back(2)  # would be lost if tail still pointed at the old node
    assert lst.to_list() == [2]
    lst.pop_front()
    lst.push_back(3)
    assert lst.to_list() == [3]


def test_find() -> None:
    lst = make(5, 7, 5)
    assert lst.find(5) == 0
    assert lst.find(7) == 1
    assert lst.find(8) == -1


def test_remove_first_occurrence_only() -> None:
    lst = make(5, 7, 5)
    assert lst.remove(5) is True
    assert lst.to_list() == [7, 5]
    assert lst.remove(42) is False
    assert lst.size() == 2


def test_remove_tail_updates_tail() -> None:
    lst = make(1, 2, 3)
    assert lst.remove(3)
    lst.push_back(4)
    assert lst.to_list() == [1, 2, 4]


def test_remove_only_element_empties_list() -> None:
    lst = make(1)
    assert lst.remove(1)
    assert lst.size() == 0
    lst.push_back(2)
    assert lst.to_list() == [2]


@pytest.mark.parametrize("values", [[], [1], [1, 2], [1, 2, 3, 4, 5]])
def test_reverse(values: list[int]) -> None:
    lst = make(*values)
    lst.reverse()
    assert lst.to_list() == values[::-1]
    # The tail must also be correct after reversal.
    lst.push_back(99)
    assert lst.to_list() == values[::-1] + [99]
