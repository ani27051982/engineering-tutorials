"""Regression: algorithms/searching.json NEW keys for the binary search lesson.

``sorted_search`` (``binary_search`` and ``lower_bound``) and ``search_rotated``.
The pre-expansion ``cases`` key stays in ``test_fixtures_algorithms_searching.py``.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from algorithms.searching.binarysearch import binary_search, lower_bound, search_rotated
from tests.regression.core_searching_fixture_support import SEARCHING, core_cases
from tests.support import assert_same

pytestmark = pytest.mark.regression


@pytest.mark.parametrize("case", core_cases("sorted_search"))
def test_binary_search_and_lower_bound_sorted_search(case: dict[str, Any]) -> None:
    assert "binary_search" in SEARCHING["sorted_search_algorithms"]
    assert_same(binary_search(case["array"], case["target"]), case["expected"], case["name"])
    assert_same(lower_bound(case["array"], case["target"]), case["lower_bound"], case["name"])


@pytest.mark.parametrize("case", core_cases("search_rotated"))
def test_search_rotated_fixture_cases(case: dict[str, Any]) -> None:
    assert_same(search_rotated(case["array"], case["target"]), case["expected"], case["name"])
