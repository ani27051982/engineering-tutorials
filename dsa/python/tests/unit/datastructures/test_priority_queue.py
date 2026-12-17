"""Unit tests for :class:`datastructures.heap.PriorityQueue` (min-priority, FIFO on ties).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import random

import pytest

from datastructures.heap import PriorityQueue

pytestmark = pytest.mark.unit


def test_empty_queue() -> None:
    pq: PriorityQueue[str] = PriorityQueue()
    assert pq.size() == 0 and pq.is_empty() and pq.drain() == []
    with pytest.raises(IndexError):
        pq.pop()
    with pytest.raises(IndexError):
        pq.peek()


def test_lower_priority_first_and_peek() -> None:
    pq: PriorityQueue[str] = PriorityQueue()
    pq.push(3, "c")
    pq.push(1, "a")
    pq.push(2, "b")
    assert pq.peek() == [1, "a"] and pq.size() == 3
    assert pq.drain() == [[1, "a"], [2, "b"], [3, "c"]]


def test_values_are_never_compared() -> None:
    pq: PriorityQueue[object] = PriorityQueue()
    first, second = object(), object()  # objects cannot be ordered with <
    pq.push(1, first)
    pq.push(1, second)
    assert pq.pop()[1] is first and pq.pop()[1] is second


def test_fifo_survives_interleaved_pops() -> None:
    pq: PriorityQueue[str] = PriorityQueue()
    pq.push(2, "a")
    pq.push(2, "b")
    assert pq.pop() == [2, "a"]
    pq.push(2, "c")  # the sequence counter is never reset
    pq.push(2, "d")
    assert pq.drain() == [[2, "b"], [2, "c"], [2, "d"]]


def test_random_matches_stable_sort() -> None:
    rng = random.Random(8)
    pq: PriorityQueue[int] = PriorityQueue()
    entries = [(rng.randint(0, 5), i) for i in range(500)]
    for priority, value in entries:
        pq.push(priority, value)
    assert pq.drain() == [[p, v] for p, v in sorted(entries, key=lambda e: e[0])]
