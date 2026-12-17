"""Regression: algorithms/dynamicprogramming.json key ``edit_distance``.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from algorithms.dynamicprogramming.editdistance import edit_distance
from tests.support import assert_same, load_fixture
from tests.support_more import case_id

pytestmark = pytest.mark.regression

CASES = load_fixture("algorithms/dynamicprogramming.json")["edit_distance"]


def test_fixture_has_cases() -> None:
    assert len(CASES) == 12


@pytest.mark.parametrize("case", CASES, ids=case_id)
def test_edit_distance(case: dict[str, Any]) -> None:
    assert_same(edit_distance(case["a"], case["b"]), case["expected"], f"{case['a']!r} -> {case['b']!r}")
