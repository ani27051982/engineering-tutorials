"""Regression: algorithms/searching.json ``cases`` and ``sorted_search`` for ``exponential_search`` (leftmost index or -1).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from algorithms.searching.exponentialsearch import exponential_search
from tests.regression.core_searching_fixture_support import core_sorted_search_params
from tests.support import assert_same

pytestmark = pytest.mark.regression


@pytest.mark.parametrize("case", core_sorted_search_params("exponential_search"))
def test_exponential_search_fixture_cases(case: dict[str, Any]) -> None:
    original = list(case["array"])
    assert_same(exponential_search(case["array"], case["target"]), case["expected"], case["name"])
    assert case["array"] == original, "search must not mutate its input"
