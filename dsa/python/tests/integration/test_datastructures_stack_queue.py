"""Integration: reverse a tutorial queue using the tutorial stack (LIFO undoes FIFO).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from datastructures.queue import Queue
from datastructures.stack import Stack

pytestmark = pytest.mark.integration


def reverse_queue(queue: Queue[int]) -> None:
    """Reverse ``queue`` in place using the tutorial stack."""
    stack: Stack[int] = Stack()
    while not queue.is_empty():
        stack.push(queue.dequeue())
    while not stack.is_empty():
        queue.enqueue(stack.pop())


@pytest.mark.parametrize("n", [0, 1, 4, 5, 17])
def test_reverse_queue_with_stack(n: int) -> None:
    q: Queue[int] = Queue()
    for i in range(n):
        q.enqueue(i)
    reverse_queue(q)
    assert q.to_list() == list(range(n))[::-1]


def test_reverse_a_wrapped_queue() -> None:
    q: Queue[int] = Queue()
    for i in range(4):
        q.enqueue(i)
    q.dequeue()
    q.enqueue(4)  # wrapped
    reverse_queue(q)
    assert [q.dequeue() for _ in range(4)] == [4, 3, 2, 1]
