"""Integration: every sorting algorithm's output works with binary_search and lower_bound.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import random
from collections.abc import Callable, Sequence

import pytest

from algorithms.searching.binarysearch import binary_search, lower_bound
from algorithms.sorting.countingsort import counting_sort
from algorithms.sorting.heapsort import heap_sort
from algorithms.sorting.insertionsort import insertion_sort
from algorithms.sorting.mergesort import merge_sort
from algorithms.sorting.quicksort import quick_sort

pytestmark = pytest.mark.integration

SORTS: list[Callable[[Sequence[int]], list[int]]] = [insertion_sort, merge_sort, quick_sort, heap_sort, counting_sort]


@pytest.mark.parametrize("sort", SORTS, ids=lambda f: f.__name__)
def test_every_element_is_found_at_its_leftmost_position(sort: Callable[[Sequence[int]], list[int]]) -> None:
    rng = random.Random(42)
    for _ in range(20):
        values = [rng.randint(-20, 20) for _ in range(rng.randint(0, 40))]
        ordered = sort(values)
        for x in values:
            first = binary_search(ordered, x)
            assert first == lower_bound(ordered, x)
            assert ordered[first] == x
            assert first == 0 or ordered[first - 1] < x  # really the leftmost copy


@pytest.mark.parametrize("sort", SORTS, ids=lambda f: f.__name__)
def test_missing_values_report_insertion_point(sort: Callable[[Sequence[int]], list[int]]) -> None:
    ordered = sort([10, 30, 20, 50, 40])
    for missing, insert_at in [(5, 0), (15, 1), (35, 3), (55, 5)]:
        assert binary_search(ordered, missing) == -1
        assert lower_bound(ordered, missing) == insert_at
