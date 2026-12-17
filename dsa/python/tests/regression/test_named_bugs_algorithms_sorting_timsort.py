"""Named regression: Timsort may reverse only STRICTLY descending runs.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.sorting.timsort import tim_sort
from tests.regression.core_named_case import core_named_case

pytestmark = pytest.mark.regression


def test_tim_sort_reverses_non_strict_descending_run() -> None:
    """Reversing ``5a 5b 4c 4d`` as one descending run swaps equal keys and breaks stability."""
    case = core_named_case("sorting", "stability_cases", "descending pairs with ties")
    assert tim_sort(case["records"], key=lambda r: r[0]) == case["expected"]
    extra = core_named_case("sorting", "extra_cases", "timsort: reverse sorted with duplicates (70)")
    assert tim_sort(extra["input"]) == extra["expected"]
