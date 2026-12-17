"""Regression: algorithms/searching.json ``ternary_search`` (index of the peak, or "error").

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from algorithms.searching.ternarysearch import ternary_search
from tests.regression.core_searching_fixture_support import core_cases
from tests.support import ERROR, assert_same

pytestmark = pytest.mark.regression


@pytest.mark.parametrize("case", core_cases("ternary_search"))
def test_ternary_search_fixture_cases(case: dict[str, Any]) -> None:
    if case["expected"] == ERROR:
        with pytest.raises(ValueError):
            ternary_search(case["array"])
    else:
        assert_same(ternary_search(case["array"]), case["expected"], case["name"])
