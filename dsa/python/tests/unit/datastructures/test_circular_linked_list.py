"""Unit tests for :class:`datastructures.linkedlist.circular_linked_list.CircularLinkedList`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from datastructures.linkedlist.circular_linked_list import CircularLinkedList

pytestmark = pytest.mark.unit


def make(*values: int) -> CircularLinkedList[int]:
    ring: CircularLinkedList[int] = CircularLinkedList()
    for v in values:
        ring.push_back(v)
    return ring


def check_ring(ring: CircularLinkedList[int]) -> None:
    """The tail's ``next`` chain must come back to the tail after exactly ``size`` steps."""
    tail = ring._tail
    assert (tail is None) == (ring.size() == 0)
    if tail is None:
        return
    node, steps = tail.next, 1
    while node is not tail:
        assert node is not None
        node, steps = node.next, steps + 1
    assert steps == ring.size()


def test_empty_ring() -> None:
    ring = make()
    assert ring.size() == 0 and ring.to_list() == [] and ring.cycle(5) == []
    for op in ("pop_front", "peek_front", "peek_back"):
        with pytest.raises(IndexError):
            getattr(ring, op)()
    ring.rotate(3)  # no-op
    assert ring.find(1) == -1 and ring.remove(1) is False
    assert ring.josephus(2) == []


def test_push_front_and_back() -> None:
    ring = make()
    ring.push_back(2)
    ring.push_front(1)
    ring.push_back(3)
    assert ring.to_list() == [1, 2, 3]
    assert (ring.peek_front(), ring.peek_back()) == (1, 3)
    check_ring(ring)


def test_pop_front_until_empty() -> None:
    ring = make(1, 2, 3)
    assert [ring.pop_front() for _ in range(3)] == [1, 2, 3]
    check_ring(ring)
    ring.push_back(4)
    assert ring.to_list() == [4]


@pytest.mark.parametrize(("k", "expected"), [(0, [1, 2, 3, 4, 5]), (2, [3, 4, 5, 1, 2]), (5, [1, 2, 3, 4, 5]), (7, [3, 4, 5, 1, 2])])
def test_rotate(k: int, expected: list[int]) -> None:
    ring = make(1, 2, 3, 4, 5)
    ring.rotate(k)
    assert ring.to_list() == expected
    assert ring.peek_back() == expected[-1]
    check_ring(ring)


def test_negative_rotate_and_cycle_raise_even_when_empty() -> None:
    for ring in (make(), make(1, 2)):
        with pytest.raises(ValueError):
            ring.rotate(-1)
        with pytest.raises(ValueError):
            ring.cycle(-1)


def test_cycle_wraps_around() -> None:
    assert make(1, 2, 3).cycle(7) == [1, 2, 3, 1, 2, 3, 1]
    assert make(1, 2, 3).cycle(0) == []


def test_find_and_remove() -> None:
    ring = make(4, 5, 4, 6)
    assert ring.find(4) == 0 and ring.find(6) == 3 and ring.find(9) == -1
    assert ring.remove(4) is True and ring.to_list() == [5, 4, 6]
    assert ring.remove(6) is True and ring.peek_back() == 4
    assert ring.remove(9) is False
    check_ring(ring)


def test_josephus_classic_example_empties_the_ring() -> None:
    ring = make(*range(1, 8))
    assert ring.josephus(3) == [3, 6, 2, 7, 5, 1, 4]
    assert ring.size() == 0 and ring.to_list() == []


def test_josephus_k_one_is_head_order_and_k_must_be_positive() -> None:
    assert make(1, 2, 3).josephus(1) == [1, 2, 3]
    for ring in (make(), make(1)):
        with pytest.raises(ValueError):
            ring.josephus(0)


def test_josephus_matches_list_simulation() -> None:
    for n in range(1, 12):
        for k in range(1, 6):
            people = list(range(n))
            expected: list[int] = []
            index = 0
            while people:
                index = (index + k - 1) % len(people)
                expected.append(people.pop(index))
            assert make(*range(n)).josephus(k) == expected
