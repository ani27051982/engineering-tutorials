"""Named regression: radix sort on negative keys.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.sorting.radixsort import radix_sort
from tests.regression.core_named_case import core_named_case

pytestmark = pytest.mark.regression


def test_radix_sort_negative_numbers() -> None:
    """Digit extraction on negative keys (``-45 % 10``) or forgetting the shift by the minimum."""
    case = core_named_case("sorting", "extra_cases", "radix with negatives")
    assert radix_sort(case["input"]) == case["expected"]
    records = core_named_case("sorting", "stability_cases", "negative keys")
    assert radix_sort(records["records"], key=lambda r: r[0]) == records["expected"]
