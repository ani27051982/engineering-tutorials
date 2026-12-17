"""Unit tests for :class:`datastructures.queue.Queue` (circular buffer).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from datastructures.queue import Queue

pytestmark = pytest.mark.unit


def test_new_queue_is_empty() -> None:
    q: Queue[int] = Queue()
    assert q.is_empty() is True
    assert q.size() == 0
    assert q.capacity() == 4


def test_fifo_order() -> None:
    q: Queue[int] = Queue()
    for i in range(3):
        q.enqueue(i)
    assert q.peek() == 0
    assert [q.dequeue() for _ in range(3)] == [0, 1, 2]
    assert q.is_empty()


def test_dequeue_and_peek_on_empty_raise() -> None:
    q: Queue[int] = Queue()
    with pytest.raises(IndexError):
        q.dequeue()
    with pytest.raises(IndexError):
        q.peek()


def test_wraps_without_growing() -> None:
    q: Queue[int] = Queue()
    for i in range(4):
        q.enqueue(i)
    q.dequeue()
    q.dequeue()
    q.enqueue(4)
    q.enqueue(5)  # these two land in slots 0 and 1: the buffer has wrapped
    assert q.capacity() == 4
    assert q.to_list() == [2, 3, 4, 5]


def test_grow_after_wrap_keeps_fifo_order() -> None:
    q: Queue[int] = Queue()
    for i in range(4):
        q.enqueue(i)
    q.dequeue()
    q.enqueue(4)  # wrapped and full
    q.enqueue(5)  # forces a grow while wrapped
    assert q.capacity() == 8
    assert [q.dequeue() for _ in range(q.size())] == [1, 2, 3, 4, 5]


def test_many_operations_match_reference_list() -> None:
    q: Queue[int] = Queue()
    reference: list[int] = []
    for i in range(200):
        q.enqueue(i)
        reference.append(i)
        if i % 3 == 0:
            assert q.dequeue() == reference.pop(0)
    assert q.to_list() == reference
    assert q.size() == len(reference)
