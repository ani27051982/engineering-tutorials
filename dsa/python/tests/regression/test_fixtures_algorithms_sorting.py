"""Regression: algorithms/sorting.json run against every EXISTING sorting algorithm.

Each sort is checked on every case and must not mutate its input. A new sorting
lesson does NOT edit this file: it adds its own
``test_fixtures_algorithms_sorting_<algorithm>.py`` that runs the same cases.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Callable, Sequence
from typing import Any

import pytest

from algorithms.sorting.countingsort import counting_sort
from algorithms.sorting.heapsort import heap_sort
from algorithms.sorting.insertionsort import insertion_sort
from algorithms.sorting.mergesort import merge_sort
from algorithms.sorting.quicksort import quick_sort
from tests.support import assert_same, load_fixture

pytestmark = pytest.mark.regression

#: The sorts that existed before the expansion; each new sort brings its own test file.
SORTS: list[Callable[[Sequence[int]], list[int]]] = [insertion_sort, merge_sort, quick_sort, heap_sort, counting_sort]
CASES = load_fixture("algorithms/sorting.json")["cases"]


@pytest.mark.parametrize("sort", SORTS, ids=lambda f: f.__name__)
@pytest.mark.parametrize("case", CASES, ids=lambda c: c["name"])
def test_sorting(sort: Callable[[Sequence[int]], list[int]], case: dict[str, Any]) -> None:
    original = list(case["input"])
    assert_same(sort(case["input"]), case["expected"], case["name"])
    assert case["input"] == original, "sort must not mutate its input"
