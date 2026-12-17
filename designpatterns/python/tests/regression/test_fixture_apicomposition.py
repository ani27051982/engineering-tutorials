"""Regression: every case in fixtures/regression/apicomposition.json.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from microservices.apicomposition import CompositionError, Order, OrderDetailsComposer, OrderLine, User
from tests.fixture_loader import load_fixture

pytestmark = pytest.mark.regression

FIXTURE = load_fixture("apicomposition")
DATA = FIXTURE["downstream"]


class FixtureServices:
    """All three downstream services, backed by the fixture's data; ``failing`` ones raise."""

    def __init__(self, failing: list[str]) -> None:
        self.failing = set(failing)

    def _check(self, service: str) -> None:
        if service in self.failing:
            raise TimeoutError(f"{service} timed out")

    def get_user(self, user_id: str) -> User:
        self._check("users")
        return User(user_id, DATA["users"][user_id]["name"])

    def get_order(self, order_id: str) -> Order:
        self._check("orders")
        raw = DATA["orders"][order_id]
        return Order(order_id, raw["user_id"], [OrderLine(*line) for line in raw["items"]])

    def recommend(self, user_id: str) -> list[str]:
        self._check("recommendations")
        return list(DATA["recommendations"][user_id])


@pytest.mark.parametrize("case", FIXTURE["cases"], ids=[c["name"] for c in FIXTURE["cases"]])
def test_api_composition_case(case: dict[str, Any]) -> None:
    services = FixtureServices(case["failing"])
    composer = OrderDetailsComposer(services, services, services)
    try:
        d = composer.get_order_details(case["user_id"], case["order_id"])
    except CompositionError:
        actual: Any = "error"
    else:
        actual = {"order_id": d.order_id, "user_name": d.user_name, "total_cents": d.total_cents,
                  "item_count": d.item_count, "recommendations": d.recommendations, "errors": d.errors}
    assert actual == case["expected"]
