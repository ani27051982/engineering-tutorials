"""Named regression: counting sort must place elements walking the input right to left.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.sorting.countingsort import counting_sort
from tests.regression.core_named_case import core_named_case

pytestmark = pytest.mark.regression


def test_counting_sort_forward_placement_unstable() -> None:
    """Placing left to right with the prefix-sum END positions reverses equal keys."""
    case = core_named_case("sorting", "stability_cases", "equal keys keep input order")
    assert counting_sort(case["records"], key=lambda r: r[0]) == case["expected"]
