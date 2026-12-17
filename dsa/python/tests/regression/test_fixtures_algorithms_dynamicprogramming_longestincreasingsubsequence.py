"""Regression: algorithms/dynamicprogramming.json key ``lis`` (longest increasing subsequence).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from algorithms.dynamicprogramming.longestincreasingsubsequence import lis_length, lis_sequence
from tests.support import assert_same, load_fixture
from tests.support_more import case_id

pytestmark = pytest.mark.regression

CASES = load_fixture("algorithms/dynamicprogramming.json")["lis"]


def test_fixture_has_cases() -> None:
    assert len(CASES) == 11


@pytest.mark.parametrize("case", CASES, ids=case_id)
def test_lis(case: dict[str, Any]) -> None:
    assert_same(lis_length(case["array"]), case["length"], f"{case['name']} length")
    assert_same(lis_sequence(case["array"]), case["sequence"], f"{case['name']} sequence")
