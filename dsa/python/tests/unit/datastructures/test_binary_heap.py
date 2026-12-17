"""Unit tests for :class:`datastructures.heap.MinHeap` and :class:`datastructures.heap.MaxHeap`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import heapq
import random

import pytest

from datastructures.heap import MaxHeap, MinHeap
from tests.support import SORT_EDGE_CASES

pytestmark = pytest.mark.unit


def check_heap_property(heap: MinHeap[int] | MaxHeap[int]) -> None:
    items = heap._items
    for i in range(1, len(items)):
        assert not heap._before(items[i], items[(i - 1) // 2]), f"child {i} above its parent"


@pytest.mark.parametrize("heap_type", [MinHeap, MaxHeap])
def test_empty_heap(heap_type: type) -> None:
    heap = heap_type()
    assert heap.size() == 0 and heap.is_empty() and heap.drain() == []
    with pytest.raises(IndexError):
        heap.pop()
    with pytest.raises(IndexError):
        heap.peek()


@pytest.mark.parametrize("values", SORT_EDGE_CASES)
def test_min_heap_drains_ascending(values: list[int]) -> None:
    heap: MinHeap[int] = MinHeap()
    for v in values:
        heap.push(v)
        check_heap_property(heap)
    assert heap.drain() == sorted(values) and heap.is_empty()


@pytest.mark.parametrize("values", SORT_EDGE_CASES)
def test_max_heap_drains_descending(values: list[int]) -> None:
    heap: MaxHeap[int] = MaxHeap(values)
    check_heap_property(heap)
    assert heap.drain() == sorted(values, reverse=True)


def test_heapify_replaces_contents() -> None:
    heap: MinHeap[int] = MinHeap([100, 200])
    heap.heapify([5, 3, 8, 1])
    check_heap_property(heap)
    assert heap.size() == 4 and heap.peek() == 1
    assert heap.drain() == [1, 3, 5, 8]
    heap.heapify([])
    assert heap.is_empty()


def test_peek_does_not_remove() -> None:
    heap: MaxHeap[int] = MaxHeap([2, 9, 4])
    assert heap.peek() == 9 and heap.size() == 3


def test_works_with_any_comparable() -> None:
    heap: MinHeap[str] = MinHeap(["pear", "apple", "fig"])
    assert heap.drain() == ["apple", "fig", "pear"]


def test_random_interleaving_matches_heapq() -> None:
    rng = random.Random(21)
    heap: MinHeap[int] = MinHeap()
    model: list[int] = []
    for _ in range(2000):
        if model and rng.random() < 0.4:
            assert heap.pop() == heapq.heappop(model)
        else:
            v = rng.randint(-100, 100)
            heap.push(v)
            heapq.heappush(model, v)
        check_heap_property(heap)
    assert heap.drain() == sorted(model)
