"""Integration: BST in-order traversal equals merge sort of the distinct inserted values.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import random

import pytest

from algorithms.sorting.mergesort import merge_sort
from datastructures.binarysearchtree import BinarySearchTree

pytestmark = pytest.mark.integration


def random_lists(seed: int, count: int = 25) -> list[list[int]]:
    rng = random.Random(seed)
    return [[rng.randint(-30, 30) for _ in range(rng.randint(0, 50))] for _ in range(count)]


@pytest.mark.parametrize("values", random_lists(7), ids=lambda v: f"n={len(v)}")
def test_bst_inorder_equals_merge_sort_of_distinct_values(values: list[int]) -> None:
    tree = BinarySearchTree()
    for v in values:
        tree.insert(v)
    assert tree.inorder() == merge_sort(list(dict.fromkeys(values)))  # distinct values, first-seen order
    assert tree.size() == len(set(values))


def test_bst_stays_sorted_while_removing_in_random_order() -> None:
    rng = random.Random(9)
    values = rng.sample(range(1000), 200)
    tree = BinarySearchTree()
    for v in values:
        tree.insert(v)
    remaining = set(values)
    for v in rng.sample(values, len(values)):
        assert tree.remove(v)
        remaining.discard(v)
        assert tree.inorder() == merge_sort(list(remaining))
