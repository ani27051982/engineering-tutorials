"""Integration 4: stack + queue, and linked list -> dynamic array -> merge sort round trip."""

from __future__ import annotations

import random

import pytest

from algorithms.sorting import merge_sort
from datastructures.array import DynamicArray
from datastructures.linkedlist import LinkedList
from datastructures.queue import Queue
from datastructures.stack import Stack

pytestmark = pytest.mark.integration


def reverse_queue(queue: Queue[int]) -> None:
    """Reverse ``queue`` in place using the tutorial stack (LIFO undoes FIFO)."""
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


@pytest.mark.parametrize("seed", range(5))
def test_linked_list_to_dynamic_array_to_merge_sort(seed: int) -> None:
    rng = random.Random(seed)
    values = [rng.randint(-100, 100) for _ in range(rng.randint(0, 40))]

    linked: LinkedList[int] = LinkedList()
    for v in values:
        linked.push_back(v)

    array: DynamicArray[int] = DynamicArray()
    for v in linked:
        array.push(v)
    assert array.to_list() == values

    ordered = merge_sort(array.to_list())
    assert ordered == sorted(values)

    # And back: rebuild a linked list from the sorted array, using push_front in reverse.
    back: LinkedList[int] = LinkedList()
    for i in range(array.size() - 1, -1, -1):
        back.push_front(ordered[i])
    assert back.to_list() == ordered
