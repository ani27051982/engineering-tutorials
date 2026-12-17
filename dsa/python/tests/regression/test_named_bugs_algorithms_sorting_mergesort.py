"""Named regression: merge sort must take the LEFT element on ties.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.sorting.mergesort import merge_sort
from tests.regression.core_named_case import core_named_case

pytestmark = pytest.mark.regression


def test_merge_sort_takes_right_on_tie() -> None:
    """``<=`` in the wrong place takes the right element on ties and breaks stability."""
    case = core_named_case("sorting", "stability_cases", "equal keys keep input order")
    assert merge_sort(case["records"], key=lambda r: r[0]) == case["expected"]
    big = core_named_case("sorting", "stability_cases", "100 records, 10 distinct keys")
    assert merge_sort(big["records"], key=lambda r: r[0]) == big["expected"]
