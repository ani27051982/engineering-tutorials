"""Regression: every case in fixtures/regression/correlationid.json.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from microservices.correlationid import (
    CORRELATION_HEADER,
    CorrelationMiddleware,
    Request,
    RequestContext,
    Response,
    is_valid_correlation_id,
    sequential_ids,
)
from tests.fixture_loader import load_fixture

pytestmark = pytest.mark.regression

FIXTURE = load_fixture("correlationid")


@pytest.mark.parametrize("case", FIXTURE["validation"], ids=lambda c: c["name"])
def test_validation_case(case: dict[str, Any]) -> None:
    assert is_valid_correlation_id(case["value"]) is case["expected"]


def checkout_chain(logs: list[str]) -> Any:
    """gateway (JSON logs) -> orders (key=value) -> payments (key=value), as the contract describes."""

    def sink(service: str, line: str) -> None:
        logs.append(f"{service}|{line}")

    def clock() -> int:
        return 1000

    def payments(request: Request, ctx: RequestContext) -> Response:
        ctx.log("INFO", "payment captured", {"amount_cents": "1999"})
        return Response(200, body="paid")

    pay = CorrelationMiddleware("payments", sequential_ids("pay-"), clock, sink).wrap(payments)

    def orders(request: Request, ctx: RequestContext) -> Response:
        ctx.log("INFO", "creating order", {"order_id": "42"})
        ctx.call(pay, Request("POST", "/payments"))
        return Response(201, body="order 42")

    order = CorrelationMiddleware("orders", sequential_ids("ord-"), clock, sink).wrap(orders)

    def gateway(request: Request, ctx: RequestContext) -> Response:
        ctx.log("INFO", "request received", {"path": request.path})
        response = ctx.call(order, Request("POST", "/orders"))
        ctx.log("INFO", "request completed", {"status": str(response.status)})
        return Response(response.status, body=response.body)

    return CorrelationMiddleware("gateway", sequential_ids("gw-"), clock, sink, "json").wrap(gateway)


@pytest.mark.parametrize("case", FIXTURE["requests"], ids=lambda c: c["name"])
def test_request_case(case: dict[str, Any]) -> None:
    logs: list[str] = []
    response = checkout_chain(logs)(Request("GET", "/checkout", dict(case["headers"])))
    actual = {"response_header": response.headers[CORRELATION_HEADER], "status": response.status, "logs": logs}
    assert actual == case["expected"]
