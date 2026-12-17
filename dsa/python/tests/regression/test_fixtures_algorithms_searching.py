"""Regression: algorithms/searching.json (binary_search leftmost index and lower_bound).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from algorithms.searching.binarysearch import binary_search, lower_bound
from tests.support import assert_same, load_fixture

pytestmark = pytest.mark.regression

CASES = load_fixture("algorithms/searching.json")["cases"]


@pytest.mark.parametrize("case", CASES, ids=lambda c: c["name"])
def test_searching(case: dict[str, Any]) -> None:
    assert_same(binary_search(case["array"], case["target"]), case["binary_search"], case["name"])
    assert_same(lower_bound(case["array"], case["target"]), case["lower_bound"], case["name"])
