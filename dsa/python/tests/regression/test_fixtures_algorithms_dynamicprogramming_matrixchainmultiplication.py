"""Regression: algorithms/dynamicprogramming.json key ``matrix_chain``.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from algorithms.dynamicprogramming.matrixchainmultiplication import matrix_chain
from tests.support import ERROR, assert_same, load_fixture
from tests.support_more import case_id

pytestmark = pytest.mark.regression

CASES = load_fixture("algorithms/dynamicprogramming.json")["matrix_chain"]


def test_fixture_has_cases() -> None:
    assert len(CASES) == 10


@pytest.mark.parametrize("case", CASES, ids=case_id)
def test_matrix_chain(case: dict[str, Any]) -> None:
    if case["cost"] == ERROR:
        assert case["parenthesization"] == ERROR
        with pytest.raises(ValueError):
            matrix_chain(case["dims"])
        return
    result = matrix_chain(case["dims"])
    assert_same(result["cost"], case["cost"], f"{case['name']} cost")
    assert_same(result["parenthesization"], case["parenthesization"], f"{case['name']} parenthesization")
