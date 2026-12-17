"""Named regressions for the binary heaps and the stable priority queue.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from datastructures.heap import MaxHeap, MinHeap, PriorityQueue

pytestmark = pytest.mark.regression


@pytest.mark.parametrize("heap_type", [MinHeap, MaxHeap], ids=["min", "max"])
def test_heap_pop_last_element(heap_type: type) -> None:
    """Popping the only element must return it and leave an empty heap (no stale root)."""
    heap = heap_type()
    heap.push(42)
    assert heap.pop() == 42
    assert heap.is_empty() and heap.size() == 0
    with pytest.raises(IndexError):
        heap.peek()
    heap.push(7)
    assert heap.peek() == 7


def test_heap_sift_down_picks_smaller_child() -> None:
    """Sift-down must swap with the smaller child (larger for a max-heap), else order breaks."""
    values = [1, 5, 2, 6, 7, 3, 4]
    low: MinHeap[int] = MinHeap(values)
    high: MaxHeap[int] = MaxHeap(values)
    assert low.drain() == sorted(values)
    assert high.drain() == sorted(values, reverse=True)
    low.heapify([9, 1, 8, 2, 7, 3])  # after popping 1, the root's children are 2 and 8
    assert [low.pop(), low.pop(), low.pop()] == [1, 2, 3]


def test_priority_queue_equal_priorities_are_fifo() -> None:
    """Ten equal priorities must come out in insertion order (a plain heap scrambles them)."""
    pq: PriorityQueue[str] = PriorityQueue()
    names = [f"job{i}" for i in range(10)]
    for name in names:
        pq.push(5, name)
    pq.push(1, "urgent")
    assert pq.pop() == [1, "urgent"]
    assert [value for _, value in pq.drain()] == names
