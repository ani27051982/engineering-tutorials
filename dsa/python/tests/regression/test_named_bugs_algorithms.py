"""Named regressions in the algorithms: each test guards against one bug that is easy to reintroduce.

The test name states the bug. If one of these fails, read its docstring before
"fixing" the test. New lessons add their named bugs in their own
``test_named_bugs_algorithms_<category>_<algorithm>.py`` instead of editing this file.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import sys

import pytest

from algorithms.graphtraversal.dfs import dfs
from algorithms.searching.binarysearch import binary_search
from algorithms.sorting.quicksort import quick_sort

pytestmark = pytest.mark.regression

# Bigger than CPython's default recursion limit (1000), so any accidental
# recursion proportional to n blows up here.
DEEP = max(10_000, sys.getrecursionlimit() * 5)


def test_quick_sort_on_10000_sorted_elements_does_not_hit_recursion_limit() -> None:
    """A first/last-element pivot recurses n deep on sorted input (RecursionError)."""
    data = list(range(DEEP))
    assert quick_sort(data) == data
    assert quick_sort(data[::-1]) == data


def test_quick_sort_on_all_equal_keys_stays_fast_and_shallow() -> None:
    """A two-way partition degrades to O(n^2) and n-deep recursion on equal keys."""
    assert quick_sort([3] * DEEP) == [3] * DEEP


def test_dfs_on_long_path_does_not_hit_recursion_limit() -> None:
    """A literally recursive DFS raises RecursionError on a path longer than ~1000 vertices."""
    path = [[v, v + 1] for v in range(DEEP - 1)]
    assert dfs(DEEP, path, directed=False, source=0) == list(range(DEEP))


def test_binary_search_returns_leftmost_not_any_duplicate() -> None:
    """A 'stop at the first mid that matches' search returns a middle copy."""
    assert binary_search([2] * 9 + [3], 2) == 0
