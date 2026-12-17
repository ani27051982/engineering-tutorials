"""Integration: quickselect and the inversion-counting merge sort agree with the sorting lessons.

* ``quickselect(xs, k) == merge_sort(xs)[k - 1]`` for every ``k``;
* the divide-and-conquer merge sort sorts exactly like the sorting lesson's merge sort,
  and its inversion count equals the number of swaps insertion sort's shifts would make.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.divideandconquer.mergesort import merge_sort_count_inversions
from algorithms.divideandconquer.quickselect import quickselect
from algorithms.sorting.insertionsort import insertion_sort
from algorithms.sorting.mergesort import merge_sort
from tests.support import random_int_lists

pytestmark = pytest.mark.integration


@pytest.mark.parametrize("items", [xs for xs in random_int_lists(seed=101, count=40) if xs])
def test_quickselect_matches_sorted_order(items: list[int]) -> None:
    ordered = merge_sort(items)
    assert [quickselect(items, k) for k in range(1, len(items) + 1)] == ordered


@pytest.mark.parametrize("items", random_int_lists(seed=202, count=40))
def test_inversion_merge_sort_matches_sorting_lessons(items: list[int]) -> None:
    result = merge_sort_count_inversions(items)
    assert result["sorted"] == merge_sort(items) == insertion_sort(items)
    shifts = 0  # insertion sort moves each element past every larger earlier element
    for j, x in enumerate(items):
        shifts += sum(1 for y in items[:j] if y > x)
    assert result["inversions"] == shifts
