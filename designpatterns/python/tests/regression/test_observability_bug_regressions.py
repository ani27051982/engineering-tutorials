"""Named regressions for the observability lessons (tracing, log aggregation, correlation id).

Each test name states the bug it guards against. Kept in its own file so these
lessons stay independent of the other microservice lessons' regressions.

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
    sequential_ids,
)
from microservices.distributedtracing import SequentialIdGenerator, SpanCollector, Tracer, parse_traceparent
from microservices.logaggregation import Aggregator, LogQuery
from tests.helpers import FakeClock

pytestmark = pytest.mark.regression


def test_traceparent_with_all_zero_trace_id_must_start_a_new_trace() -> None:
    """Bug: accepting an all-zero trace id glued unrelated requests into one giant trace."""
    header = "00-" + "0" * 32 + "-00f067aa0ba902b7-01"
    assert parse_traceparent(header) is None
    span = Tracer("s", FakeClock(), SequentialIdGenerator(), SpanCollector()).start_span_from_headers(
        "x", {"traceparent": header})
    assert span.parent_id is None and span.trace_id != "0" * 32


def test_child_span_must_keep_the_parent_trace_id() -> None:
    """Bug: drawing a fresh trace id for every span split one request into many traces."""
    tracer = Tracer("s", FakeClock(), SequentialIdGenerator(), SpanCollector())
    root = tracer.start_span("root")
    grandchild = tracer.start_span("b", tracer.start_span("a", root.context()).context())
    assert grandchild.trace_id == root.trace_id


def test_query_results_with_equal_timestamps_keep_arrival_order() -> None:
    """Bug: sorting by (timestamp, service) or with an unstable sort reordered same-millisecond lines."""
    agg = Aggregator()
    for service, msg in [("zeta", "first"), ("alpha", "second"), ("mid", "third")]:
        agg.ingest(service, f"ts=5 level=INFO msg={msg}")
    assert [r.message for r in agg.query(LogQuery())] == ["first", "second", "third"]


def test_unparseable_line_is_counted_not_raised() -> None:
    """Bug: one malformed line raised out of ingest and stopped the whole pipeline."""
    agg = Aggregator()
    assert agg.ingest("orders", '{"ts":1,"level":"INFO","msg":"x"') is False
    assert agg.ingest("orders", "ts=2 level=INFO msg=y") is True
    assert agg.dropped_count() == 1


def test_invalid_incoming_correlation_id_is_replaced_not_echoed() -> None:
    """Bug: echoing the raw header let a client inject CR/LF and forge response headers and log lines."""
    lines: list[str] = []
    mw = CorrelationMiddleware("gw", sequential_ids("gw-"), FakeClock(), lambda s, line: lines.append(line))
    evil = "x\r\nSet-Cookie: admin=1"
    response = mw.wrap(lambda req, ctx: Response(200))(Request("GET", "/", {CORRELATION_HEADER: evil}))
    assert response.headers[CORRELATION_HEADER] == "gw-1"
    assert all("Set-Cookie" not in line for line in lines)


def test_downstream_request_carries_the_same_id_not_a_new_one() -> None:
    """Bug: the downstream service generated its own id because the caller forgot the header."""
    seen: list[str] = []
    pay = CorrelationMiddleware("pay", sequential_ids("pay-"), FakeClock(), lambda s, line: None).wrap(
        lambda req, ctx: (seen.append(ctx.correlation_id), Response(200))[1])
    orders = CorrelationMiddleware("orders", sequential_ids("ord-"), FakeClock(), lambda s, line: None).wrap(
        lambda req, ctx: ctx.call(pay, Request("POST", "/pay")))
    orders(Request("GET", "/", {CORRELATION_HEADER: "abc"}))
    assert seen == ["abc"]


def test_control_characters_cannot_forge_or_garble_a_key_value_line() -> None:
    """Bug: only ``\\n`` was escaped, so a bare CR, a terminal escape or U+2028 reached the log as it was."""
    lines: list[str] = []

    def handler(request: Request, context: RequestContext) -> Response:
        context.log("INFO", "ok\rts=1", {"agent": "\x1b[2K\u2028\t", "path": "/a\r\n\"\\"})
        return Response(200)

    CorrelationMiddleware("gw", sequential_ids("gw-"), lambda: 0, lambda _s, line: lines.append(line)).wrap(handler)(
        Request("GET", "/"))
    assert lines == [
        'ts=0 level=INFO msg="ok\\rts=1" agent="\\u001b[2K\\u2028\t" correlation_id=gw-1 path="/a\\r\\n\\"\\\\"'
    ]


def test_deeply_nested_json_is_dropped_not_raised() -> None:
    """Bug: ``json.loads`` raises RecursionError here, so one line stopped the aggregator."""
    aggregator = Aggregator()
    assert aggregator.ingest("orders", '{"msg":' + "[" * 200_000) is False
    assert aggregator.dropped_count() == 1
