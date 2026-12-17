"""Regression: algorithms/searching.json ``linear_search`` (first index in an unsorted list, or -1).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from algorithms.searching.linearsearch import linear_search
from tests.regression.core_searching_fixture_support import core_cases
from tests.support import assert_same

pytestmark = pytest.mark.regression


@pytest.mark.parametrize("case", core_cases("linear_search"))
def test_linear_search_fixture_cases(case: dict[str, Any]) -> None:
    assert_same(linear_search(case["array"], case["target"]), case["expected"], case["name"])
