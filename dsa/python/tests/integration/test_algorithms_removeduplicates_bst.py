"""Integration: remove_duplicates(merge_sort(xs)) equals the in-order traversal of a BST of xs.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import random

import pytest

from algorithms.sorting.mergesort import merge_sort
from algorithms.twopointers.removeduplicates import remove_duplicates
from datastructures.binarysearchtree import BinarySearchTree

pytestmark = pytest.mark.integration


def random_lists(seed: int, count: int = 25) -> list[list[int]]:
    rng = random.Random(seed)
    return [[rng.randint(-30, 30) for _ in range(rng.randint(0, 50))] for _ in range(count)]


@pytest.mark.parametrize("values", random_lists(8), ids=lambda v: f"n={len(v)}")
def test_remove_duplicates_of_merge_sort_equals_bst_inorder(values: list[int]) -> None:
    tree = BinarySearchTree()
    for v in values:
        tree.insert(v)
    assert remove_duplicates(merge_sort(values)) == tree.inorder()
