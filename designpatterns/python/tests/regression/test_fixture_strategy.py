"""Regression: every case in fixtures/regression/strategy.json.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from behavioral.strategy import create_strategy
from tests.fixture_loader import load_fixture

pytestmark = pytest.mark.regression

CASES = load_fixture("strategy")["cases"]


@pytest.mark.parametrize(
    "case", CASES, ids=lambda c: f"{c['strategy']}-{c['unit_price_cents']}x{c['quantity']}"
)
def test_strategy_case(case: dict[str, Any]) -> None:
    strategy = create_strategy(case["strategy"], case["params"])
    assert strategy.price(case["unit_price_cents"], case["quantity"]) == case["expected_cents"]
