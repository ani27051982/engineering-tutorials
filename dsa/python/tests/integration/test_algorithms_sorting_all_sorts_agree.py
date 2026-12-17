"""Integration: all 11 sorting lessons agree with each other (and with ``sorted``) on seeded random inputs.

The stable ones must also agree on records with many equal keys.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import random
from collections.abc import Callable
from typing import Any

import pytest

from algorithms.sorting.bubblesort import bubble_sort
from algorithms.sorting.bucketsort import bucket_sort
from algorithms.sorting.countingsort import counting_sort
from algorithms.sorting.heapsort import heap_sort
from algorithms.sorting.insertionsort import insertion_sort
from algorithms.sorting.mergesort import merge_sort
from algorithms.sorting.quicksort import quick_sort
from algorithms.sorting.radixsort import radix_sort
from algorithms.sorting.selectionsort import selection_sort
from algorithms.sorting.shellsort import shell_sort
from algorithms.sorting.timsort import tim_sort

pytestmark = pytest.mark.integration

ALL_SORTS: list[Callable[[list[int]], list[int]]] = [
    bubble_sort, selection_sort, insertion_sort, merge_sort, quick_sort, heap_sort,
    counting_sort, radix_sort, bucket_sort, shell_sort, tim_sort,
]
STABLE_SORTS: list[Callable[..., list[Any]]] = [
    bubble_sort, insertion_sort, merge_sort, counting_sort, radix_sort, bucket_sort, tim_sort,
]


@pytest.mark.parametrize("seed", range(25))
def test_core_all_sorts_agree_on_random_lists(seed: int) -> None:
    rng = random.Random(seed)
    low = rng.choice([-5, -1000, -10**9])  # narrow ranges (duplicates) up to wide ranges
    values = [rng.randint(low, -low) for _ in range(rng.randint(0, 120))]
    results = {sort.__name__: sort(values) for sort in ALL_SORTS if low > -10**9 or sort is not counting_sort}
    assert all(result == sorted(values) for result in results.values()), results


@pytest.mark.parametrize("seed", range(10))
def test_core_stable_sorts_agree_on_records(seed: int) -> None:
    rng = random.Random(1000 + seed)
    records = [[rng.randint(-3, 3), i] for i in range(rng.randint(0, 150))]
    expected = sorted(records, key=lambda r: r[0])  # Python's sort is stable
    for sort in STABLE_SORTS:
        assert sort(records, key=lambda r: r[0]) == expected, sort.__name__
