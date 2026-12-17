"""Unit tests for the correlation id middleware (microservices/correlationid).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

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
from tests.helpers import FakeClock

pytestmark = pytest.mark.unit


@pytest.mark.parametrize(
    ("value", "valid"),
    [("abc", True), ("a" * 64, True), ("A.b_c-9", True), ("", False), ("a" * 65, False),
     ("a b", False), ("a\nb", False), ("caf\u00e9", False), (None, False)],
)
def test_is_valid_correlation_id(value: str | None, valid: bool) -> None:
    assert is_valid_correlation_id(value) is valid


def test_sequential_ids() -> None:
    ids = sequential_ids("cid-")
    assert [ids(), ids()] == ["cid-1", "cid-2"]


class Fixture:
    def __init__(self, log_format: str = "kv") -> None:
        self.lines: list[tuple[str, str]] = []
        self.seen: list[RequestContext] = []
        self.middleware = CorrelationMiddleware("orders", sequential_ids("ord-"), FakeClock(7),
                                                lambda s, line: self.lines.append((s, line)), log_format)

    def handler(self, request: Request, ctx: RequestContext) -> Response:
        self.seen.append(ctx)
        ctx.log("info", "handled", {"path": request.path})
        return Response(200, {"x-correlation-id": "handler-tried-to-change-it"}, "ok")


def test_missing_header_gets_a_generated_id_echoed_in_the_response() -> None:
    f = Fixture()
    response = f.middleware.wrap(f.handler)(Request("GET", "/orders"))
    assert response.headers == {CORRELATION_HEADER: "ord-1"}
    assert f.lines == [("orders", "ts=7 level=INFO msg=handled correlation_id=ord-1 path=/orders")]


def test_valid_header_is_reused_case_insensitively() -> None:
    f = Fixture()
    response = f.middleware.wrap(f.handler)(Request("GET", "/", {"x-CORRELATION-id": "abc"}))
    assert f.seen[0].correlation_id == "abc"
    assert response.headers[CORRELATION_HEADER] == "abc"


@pytest.mark.parametrize("bad", ["", "x" * 65, "a b", "a\r\nb"])
def test_invalid_header_is_replaced_and_a_warning_logged(bad: str) -> None:
    f = Fixture("json")
    response = f.middleware.wrap(f.handler)(Request("GET", "/", {CORRELATION_HEADER: bad}))
    assert response.headers[CORRELATION_HEADER] == "ord-1"
    assert f.lines[0] == ("orders", '{"ts":7,"level":"WARN","msg":"invalid correlation id replaced",'
                                    '"correlation_id":"ord-1"}')
    assert all(bad not in line for _, line in f.lines if bad)


def test_handler_sees_the_id_in_its_request_headers() -> None:
    received: list[Request] = []

    def handler(request: Request, ctx: RequestContext) -> Response:
        received.append(request)
        return Response(204)

    mw = CorrelationMiddleware("s", sequential_ids("g-"), FakeClock(), lambda s, line: None)
    mw.wrap(handler)(Request("GET", "/", {"X-CORRELATION-ID": "bad id"}))
    assert received[0].headers == {CORRELATION_HEADER: "g-1"}


def test_downstream_call_carries_the_same_id() -> None:
    seen: list[str] = []
    downstream_mw = CorrelationMiddleware("payments", sequential_ids("pay-"), FakeClock(), lambda s, line: None)

    def payments(request: Request, ctx: RequestContext) -> Response:
        seen.append(ctx.correlation_id)
        return Response(200)

    pay = downstream_mw.wrap(payments)
    upstream_mw = CorrelationMiddleware("orders", sequential_ids("ord-"), FakeClock(), lambda s, line: None)

    def orders(request: Request, ctx: RequestContext) -> Response:
        out = ctx.outgoing(Request("POST", "/pay", {"x-correlation-id": "stale"}))
        assert out.headers == {CORRELATION_HEADER: ctx.correlation_id}
        return ctx.call(pay, Request("POST", "/pay"))

    upstream_mw.wrap(orders)(Request("GET", "/"))
    assert seen == ["ord-1"]


def test_log_overrides_a_correlation_id_field_and_rejects_unknown_levels() -> None:
    f = Fixture()

    def handler(request: Request, ctx: RequestContext) -> Response:
        ctx.log("ERROR", "boom", {"correlation_id": "forged"})
        with pytest.raises(ValueError):
            ctx.log("FATAL", "nope")
        return Response(500)

    f.middleware.wrap(handler)(Request("GET", "/"))
    assert f.lines == [("orders", "ts=7 level=ERROR msg=boom correlation_id=ord-1")]


def test_unknown_log_format_is_rejected() -> None:
    with pytest.raises(ValueError):
        CorrelationMiddleware("s", sequential_ids("x"), FakeClock(), lambda s, line: None, "xml")
