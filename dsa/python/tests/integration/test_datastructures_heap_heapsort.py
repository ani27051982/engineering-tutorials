"""Integration: draining the heap lessons equals the heap sort lesson (and the stable PQ equals a stable sort).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.sorting.heapsort import heap_sort
from algorithms.sorting.mergesort import merge_sort
from datastructures.heap import MaxHeap, MinHeap, PriorityQueue
from tests.support import SORT_EDGE_CASES, random_int_lists

pytestmark = pytest.mark.integration

INPUTS = SORT_EDGE_CASES + random_int_lists(seed=31)


@pytest.mark.parametrize("values", INPUTS, ids=lambda v: f"n={len(v)}")
def test_min_heap_drain_equals_heap_sort(values: list[int]) -> None:
    pushed: MinHeap[int] = MinHeap()
    for v in values:
        pushed.push(v)
    expected = heap_sort(values)
    assert pushed.drain() == expected
    assert MinHeap(values).drain() == expected  # bottom-up heapify gives the same order


@pytest.mark.parametrize("values", INPUTS, ids=lambda v: f"n={len(v)}")
def test_max_heap_drain_equals_reversed_heap_sort(values: list[int]) -> None:
    assert MaxHeap(values).drain() == heap_sort(values)[::-1]


@pytest.mark.parametrize("values", random_int_lists(seed=32, low=0, high=5), ids=lambda v: f"n={len(v)}")
def test_priority_queue_is_a_stable_sort_like_merge_sort(values: list[int]) -> None:
    """Tag each priority with its position: merge sort (stable) must give the PQ's FIFO-on-ties order."""
    pq: PriorityQueue[int] = PriorityQueue()
    for position, priority in enumerate(values):
        pq.push(priority, position)
    tagged = merge_sort([(priority, position) for position, priority in enumerate(values)])
    assert pq.drain() == [[priority, position] for priority, position in tagged]
