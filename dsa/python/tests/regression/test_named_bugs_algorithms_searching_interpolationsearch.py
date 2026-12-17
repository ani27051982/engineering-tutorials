"""Named regression: interpolation search on a window of equal values.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.searching.interpolationsearch import interpolation_search
from tests.regression.core_named_case import core_named_case

pytestmark = pytest.mark.regression


def test_interpolation_search_all_equal_divides_by_zero() -> None:
    """``items[hi] - items[lo] == 0`` must probe ``lo`` instead of dividing (ZeroDivisionError)."""
    for name in ("all equal hit", "all equal miss above", "all equal miss below"):
        case = core_named_case("searching", "sorted_search", name)
        assert interpolation_search(case["array"], case["target"]) == case["expected"], name
    assert interpolation_search([1, 4, 4, 4, 9], 4) == 1  # window shrinks to all-equal mid-search
