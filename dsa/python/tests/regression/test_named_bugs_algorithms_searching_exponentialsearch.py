"""Named regression: exponential search must cover index 0 and the last index.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.searching.exponentialsearch import exponential_search
from tests.regression.core_named_case import core_named_case

pytestmark = pytest.mark.regression


def test_exponential_search_skips_index_zero_or_last() -> None:
    """Searching from ``bound`` (not ``bound // 2``) or not clamping to ``n - 1`` misses the ends."""
    for name in ("multiples of three first", "target at index 16 of 17", "multiples of three last"):
        case = core_named_case("searching", "sorted_search", name)
        assert exponential_search(case["array"], case["target"]) == case["expected"], name
