"""Regression: every case in fixtures/regression/state.json.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from behavioral.state import InvalidTransitionError, Order
from tests.fixture_loader import load_fixture

pytestmark = pytest.mark.regression

DATA = load_fixture("state")


def test_initial_state_matches_fixture() -> None:
    assert Order().state == DATA["initial_state"]


@pytest.mark.parametrize("case", DATA["cases"], ids=lambda c: c["name"])
def test_state_case(case: dict[str, Any]) -> None:
    order, results = Order(), []
    for event in case["events"]:
        try:
            results.append(order.handle(event))
        except InvalidTransitionError:
            results.append("error")
    assert results == case["expected"]
