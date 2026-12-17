"""Unit tests for :class:`datastructures.linkedlist.doubly_linked_list.DoublyLinkedList`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import random

import pytest

from datastructures.linkedlist.doubly_linked_list import DoublyLinkedList

pytestmark = pytest.mark.unit


def check_links(lst: DoublyLinkedList[int]) -> None:
    """Assert the structural invariants by walking the private links."""
    head, tail = lst._head, lst._tail
    assert (head is None) == (tail is None) == (lst.size() == 0)
    if head is not None and tail is not None:
        assert head.prev is None and tail.next is None
    node, count = head, 0
    while node is not None:
        if node.next is not None:
            assert node.next.prev is node
        node, count = node.next, count + 1
    assert count == lst.size()
    assert lst.to_list_reverse() == lst.to_list()[::-1]


def make(*values: int) -> DoublyLinkedList[int]:
    lst: DoublyLinkedList[int] = DoublyLinkedList()
    for v in values:
        lst.push_back(v)
    return lst


def test_new_list_is_empty() -> None:
    lst = make()
    assert lst.size() == 0 and lst.to_list() == [] and lst.to_list_reverse() == []
    check_links(lst)


@pytest.mark.parametrize("op", ["pop_front", "pop_back", "peek_front", "peek_back"])
def test_empty_list_end_operations_raise(op: str) -> None:
    with pytest.raises(IndexError):
        getattr(make(), op)()


def test_push_and_pop_at_both_ends() -> None:
    lst = make()
    lst.push_back(2)
    lst.push_front(1)
    lst.push_back(3)
    assert lst.to_list() == [1, 2, 3]
    assert (lst.peek_front(), lst.peek_back()) == (1, 3)
    assert lst.pop_back() == 3 and lst.pop_front() == 1
    assert lst.to_list() == [2]
    check_links(lst)


@pytest.mark.parametrize("index", [-1, 3, 100])
def test_get_and_remove_at_out_of_range_raise(index: int) -> None:
    lst = make(1, 2, 3)
    with pytest.raises(IndexError):
        lst.get(index)
    with pytest.raises(IndexError):
        lst.remove_at(index)
    assert lst.to_list() == [1, 2, 3]  # a failed operation changes nothing


def test_get_walks_from_either_end() -> None:
    lst = make(*range(10))
    assert [lst.get(i) for i in range(10)] == list(range(10))


@pytest.mark.parametrize("index", [-1, 4])
def test_insert_out_of_range_raises(index: int) -> None:
    lst = make(1, 2, 3)
    with pytest.raises(IndexError):
        lst.insert(index, 9)
    check_links(lst)


def test_insert_at_front_middle_and_end() -> None:
    lst = make(2, 4)
    lst.insert(0, 1)
    lst.insert(2, 3)
    lst.insert(4, 5)  # index == size appends
    assert lst.to_list() == [1, 2, 3, 4, 5]
    check_links(lst)


def test_remove_at_returns_value_and_relinks() -> None:
    lst = make(1, 2, 3, 4)
    assert lst.remove_at(1) == 2
    assert lst.remove_at(2) == 4
    assert lst.remove_at(0) == 1
    assert lst.to_list() == [3]
    check_links(lst)


def test_find_and_remove_first_occurrence() -> None:
    lst = make(5, 7, 5, 9)
    assert lst.find(5) == 0 and lst.find(9) == 3 and lst.find(42) == -1
    assert lst.remove(5) is True
    assert lst.to_list() == [7, 5, 9]
    assert lst.remove(42) is False
    check_links(lst)


def test_reverse_empty_single_and_many() -> None:
    for values in ([], [1], [1, 2], [1, 2, 3, 4, 5]):
        lst = make(*values)
        lst.reverse()
        assert lst.to_list() == values[::-1]
        check_links(lst)


def test_random_operations_match_python_list() -> None:
    rng = random.Random(11)
    lst: DoublyLinkedList[int] = DoublyLinkedList()
    model: list[int] = []
    for step in range(2000):
        op = rng.randrange(7)
        if op == 0:
            lst.push_front(step)
            model.insert(0, step)
        elif op == 1:
            lst.push_back(step)
            model.append(step)
        elif op == 2 and model:
            assert lst.pop_front() == model.pop(0)
        elif op == 3 and model:
            assert lst.pop_back() == model.pop()
        elif op == 4:
            i = rng.randint(0, len(model))
            lst.insert(i, step)
            model.insert(i, step)
        elif op == 5 and model:
            i = rng.randrange(len(model))
            assert lst.remove_at(i) == model.pop(i)
        elif op == 6:
            lst.reverse()
            model.reverse()
    assert lst.to_list() == model
    check_links(lst)
