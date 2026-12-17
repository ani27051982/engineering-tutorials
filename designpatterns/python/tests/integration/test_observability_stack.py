"""Integration: correlation id + trace context + log aggregation across three services.

One checkout request goes gateway -> orders -> payments, all in-process. Every
service is wrapped by the correlation middleware, opens a span from the
incoming ``traceparent`` and logs through its request context into one
aggregator (the gateway and payments write JSON, orders writes key=value).
Afterwards the logs are queried by correlation id and by trace id, and the
rebuilt trace tree must match the call graph.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from microservices.correlationid import CORRELATION_HEADER, CorrelationMiddleware, Request, RequestContext, Response
from microservices.distributedtracing import SequentialIdGenerator, SpanCollector, Tracer, build_trace, inject
from microservices.logaggregation import Aggregator, LogLevel, LogQuery
from tests.helpers import FakeClock

pytestmark = pytest.mark.integration


class Shop:
    """Three wrapped services sharing one clock, one collector and one aggregator."""

    def __init__(self, payment_declined: bool = False) -> None:
        self.clock = FakeClock(1000)
        self.collector = SpanCollector()
        self.logs = Aggregator()
        ids = SequentialIdGenerator()
        cids = iter(f"cid-{n}" for n in range(1, 100))

        def tracer(service: str) -> Tracer:
            return Tracer(service, self.clock, ids, self.collector)

        def middleware(service: str, fmt: str) -> CorrelationMiddleware:
            return CorrelationMiddleware(service, lambda: next(cids), self.clock, self.logs.ingest, fmt)

        pay_tracer, order_tracer, gw_tracer = tracer("payments"), tracer("orders"), tracer("gateway")

        def payments(request: Request, ctx: RequestContext) -> Response:
            span = pay_tracer.start_span_from_headers("POST /payments", request.headers)
            self.clock.advance(30)
            if payment_declined:
                span.set_status("ERROR")
                ctx.log("ERROR", "card declined", {"trace_id": span.trace_id})
                span.end()
                return Response(402, body="declined")
            span.set_status("OK")
            ctx.log("INFO", "payment captured", {"trace_id": span.trace_id, "amount_cents": "1999"})
            span.end()
            return Response(200, body="paid")

        self.payments = middleware("payments", "json").wrap(payments)

        def orders(request: Request, ctx: RequestContext) -> Response:
            span = order_tracer.start_span_from_headers("POST /orders", request.headers)
            self.clock.advance(5)
            ctx.log("INFO", "creating order", {"trace_id": span.trace_id, "order_id": "42"})
            paid = ctx.call(self.payments, Request("POST", "/payments", inject(span.context(), {})))
            self.clock.advance(2)
            if paid.status != 200:
                ctx.log("WARN", "order cancelled", {"trace_id": span.trace_id, "order_id": "42"})
            span.end()
            return Response(201 if paid.status == 200 else 409)

        self.orders = middleware("orders", "kv").wrap(orders)

        def gateway(request: Request, ctx: RequestContext) -> Response:
            span = gw_tracer.start_span_from_headers("GET /checkout", request.headers)
            ctx.log("INFO", "request received", {"trace_id": span.trace_id, "path": request.path})
            self.clock.advance(1)
            response = ctx.call(self.orders, Request("POST", "/orders", inject(span.context(), {})))
            self.clock.advance(1)
            ctx.log("INFO", "request completed", {"trace_id": span.trace_id, "status": str(response.status)})
            span.end()
            return Response(response.status)

        self.gateway = middleware("gateway", "json").wrap(gateway)


def lines(records: list) -> list[str]:
    return [f"{r.timestamp_ms} {r.service} {r.level.name} {r.message}" for r in records]


def test_one_id_and_one_trace_follow_the_request_through_three_services() -> None:
    shop = Shop()
    response = shop.gateway(Request("GET", "/checkout"))
    assert response.status == 201
    cid = response.headers[CORRELATION_HEADER]
    assert cid == "cid-1"  # generated once at the edge, reused downstream

    by_cid = shop.logs.query(LogQuery(fields={"correlation_id": cid}))
    assert lines(by_cid) == [
        "1000 gateway INFO request received",
        "1006 orders INFO creating order",
        "1036 payments INFO payment captured",
        "1039 gateway INFO request completed",
    ]
    assert shop.logs.dropped_count() == 0

    # The logs carry the trace id too, so logs and traces can be joined.
    [trace_id] = shop.collector.trace_ids()
    assert shop.logs.query(LogQuery(fields={"trace_id": trace_id})) == by_cid

    tree = build_trace(shop.collector.trace(trace_id))
    assert tree.render() == [
        "gateway:GET /checkout 39ms",
        "  orders:POST /orders 37ms",
        "    payments:POST /payments 30ms",
    ]
    assert [n.span.service for n in tree.critical_path()] == ["gateway", "orders", "payments"]


def test_client_supplied_ids_are_continued_and_requests_stay_separate() -> None:
    shop = Shop()
    client_trace = "4bf92f3577b34da6a3ce929d0e0e4736"
    shop.gateway(Request("GET", "/checkout", {"x-correlation-id": "client-7",
                                              "traceparent": f"00-{client_trace}-00f067aa0ba902b7-01"}))
    shop.gateway(Request("GET", "/checkout"))

    assert shop.collector.trace_ids() == [client_trace, "0" * 31 + "1"]
    tree = build_trace(shop.collector.trace(client_trace))
    assert tree.roots()[0].span.parent_id == "00f067aa0ba902b7"  # the client's span, not collected here
    assert len(shop.logs.query(LogQuery(fields={"correlation_id": "client-7"}))) == 4
    assert len(shop.logs.query(LogQuery(fields={"correlation_id": "cid-1"}))) == 4


def test_a_declined_payment_is_found_by_level_and_marked_in_the_trace() -> None:
    shop = Shop(payment_declined=True)
    response = shop.gateway(Request("GET", "/checkout", {CORRELATION_HEADER: "bad id with spaces"}))
    assert response.status == 409
    cid = response.headers[CORRELATION_HEADER]
    problems = shop.logs.query(LogQuery(fields={"correlation_id": cid}, min_level="WARN"))
    assert lines(problems) == [
        "1000 gateway WARN invalid correlation id replaced",
        "1036 payments ERROR card declined",
        "1038 orders WARN order cancelled",
    ]
    counts = shop.logs.count_by_level(LogQuery(fields={"correlation_id": cid}))
    assert counts[LogLevel.ERROR] == 1 and counts[LogLevel.WARN] == 2
    [trace_id] = shop.collector.trace_ids()
    assert build_trace(shop.collector.trace(trace_id)).render()[-1] == "    payments:POST /payments 30ms ERROR"
