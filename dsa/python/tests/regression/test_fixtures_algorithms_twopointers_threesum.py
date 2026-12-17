"""Regression: algorithms/twopointers.json key ``three_sum``.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from algorithms.twopointers.threesum import three_sum
from tests.support import assert_same, load_fixture
from tests.support_more import case_id

pytestmark = pytest.mark.regression

CASES = load_fixture("algorithms/twopointers.json")["three_sum"]


def test_fixture_has_cases() -> None:
    assert len(CASES) == 9


@pytest.mark.parametrize("case", CASES, ids=case_id)
def test_three_sum(case: dict[str, Any]) -> None:
    assert_same(three_sum(case["array"], case["target"]), case["expected"], case["name"])
