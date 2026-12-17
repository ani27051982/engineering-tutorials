"""Integration: every sorted-search lesson agrees with binary_search on lists produced by the sorts.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import random

import pytest

from algorithms.searching.binarysearch import binary_search, lower_bound
from algorithms.searching.exponentialsearch import exponential_search
from algorithms.searching.interpolationsearch import interpolation_search
from algorithms.searching.jumpsearch import jump_search
from algorithms.searching.linearsearch import linear_search
from algorithms.searching.ternarysearch import ternary_search
from algorithms.sorting.timsort import tim_sort

pytestmark = pytest.mark.integration


@pytest.mark.parametrize("seed", range(40))
def test_core_sorted_searches_agree_with_binary_search(seed: int) -> None:
    rng = random.Random(seed)
    values = tim_sort([rng.randint(-30, 30) for _ in range(rng.randint(0, 80))])
    for target in range(-32, 33):
        expected = binary_search(values, target)
        assert jump_search(values, target) == expected
        assert interpolation_search(values, target) == expected
        assert exponential_search(values, target) == expected
        # On sorted data the first match of a linear scan is the leftmost copy too.
        assert linear_search(values, target) == expected
        if expected != -1:
            assert lower_bound(values, target) == expected


@pytest.mark.parametrize("seed", range(20))
def test_core_ternary_search_finds_the_maximum_of_unimodal_lists(seed: int) -> None:
    rng = random.Random(500 + seed)
    distinct = rng.sample(range(-500, 500), rng.randint(1, 60))
    peak = max(distinct)
    rest = [v for v in distinct if v != peak]
    split = rng.randint(0, len(rest))
    left, right = tim_sort(rest[:split]), tim_sort(rest[split:])[::-1]
    items = left + [peak] + right
    assert items[ternary_search(items)] == peak
