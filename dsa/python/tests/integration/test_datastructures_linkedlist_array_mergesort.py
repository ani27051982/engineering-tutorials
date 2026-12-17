"""Integration: linked list -> dynamic array -> merge sort -> linked list round trip.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import random

import pytest

from algorithms.sorting.mergesort import merge_sort
from datastructures.array import DynamicArray
from datastructures.linkedlist import LinkedList

pytestmark = pytest.mark.integration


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
