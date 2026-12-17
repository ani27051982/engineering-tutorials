"""Unit tests for :class:`datastructures.queue.deque.Deque` (circular buffer, both ends).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import collections
import random

import pytest

from datastructures.queue.deque import Deque

pytestmark = pytest.mark.unit


def test_new_deque_is_empty_with_capacity_four() -> None:
    d: Deque[int] = Deque()
    assert d.is_empty() is True and d.size() == 0 and d.capacity() == 4 and d.to_list() == []


@pytest.mark.parametrize("op", ["pop_front", "pop_back", "peek_front", "peek_back"])
def test_empty_deque_raises(op: str) -> None:
    with pytest.raises(IndexError):
        getattr(Deque(), op)()


def test_push_front_and_back() -> None:
    d: Deque[int] = Deque()
    d.push_back(2)
    d.push_front(1)
    d.push_back(3)
    assert d.to_list() == [1, 2, 3]
    assert (d.peek_front(), d.peek_back()) == (1, 3)
    assert d.pop_front() == 1 and d.pop_back() == 3 and d.to_list() == [2]


@pytest.mark.parametrize("index", [-1, 3])
def test_get_out_of_range_raises(index: int) -> None:
    d: Deque[int] = Deque()
    for v in (1, 2, 3):
        d.push_back(v)
    with pytest.raises(IndexError):
        d.get(index)


def test_capacity_doubles_and_never_shrinks() -> None:
    d: Deque[int] = Deque()
    for v in range(5):
        d.push_front(v)
    assert d.capacity() == 8 and d.to_list() == [4, 3, 2, 1, 0]
    while not d.is_empty():
        d.pop_back()
    assert d.capacity() == 8


def test_random_operations_match_collections_deque() -> None:
    rng = random.Random(5)
    d: Deque[int] = Deque()
    model: collections.deque[int] = collections.deque()
    for step in range(3000):
        op = rng.randrange(4)
        if op == 0:
            d.push_front(step)
            model.appendleft(step)
        elif op == 1:
            d.push_back(step)
            model.append(step)
        elif op == 2 and model:
            assert d.pop_front() == model.popleft()
        elif op == 3 and model:
            assert d.pop_back() == model.pop()
        assert d.size() == len(model)
        if model:
            i = rng.randrange(len(model))
            assert d.get(i) == model[i]
    assert d.to_list() == list(model)
