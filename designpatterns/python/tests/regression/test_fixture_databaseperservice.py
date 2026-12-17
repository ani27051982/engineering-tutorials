"""Regression: every case in fixtures/regression/databaseperservice.json.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from microservices.databaseperservice import CustomerService, OrderService
from tests.fixture_loader import load_fixture

pytestmark = pytest.mark.regression

CASES = load_fixture("databaseperservice")["cases"]


def run(ops: list[list[Any]]) -> list[Any]:
    customers = CustomerService()
    orders = OrderService(customers)
    calls = {
        "register_customer": lambda cid, limit: customers.register_customer(cid, limit),
        "reserve_credit": lambda cid, oid, amount: customers.reserve_credit(cid, oid, amount),
        "release_credit": customers.release_credit,
        "available_credit": customers.available_credit,
        # place_order returns the Order; the fixture only records success (null).
        "place_order": lambda oid, cid, amount: orders.place_order(oid, cid, amount) and None,
        "cancel_order": orders.cancel_order,
        "order_status": lambda oid: orders.order_status(oid).value,
    }
    out: list[Any] = []
    for op, *args in ops:
        try:
            out.append(calls[op](*args))
        except Exception:  # noqa: BLE001 - the fixture only says "error"
            out.append("error")
    return out


@pytest.mark.parametrize("case", CASES, ids=lambda c: c["name"])
def test_database_per_service_case(case: dict[str, Any]) -> None:
    assert run(case["ops"]) == case["expected"]
