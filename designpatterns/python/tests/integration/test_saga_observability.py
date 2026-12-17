"""Integration: an order saga that is traced, correlated and logged.

The orders service is wrapped by the correlation middleware and runs the saga
lesson's orchestrator. Every step and every compensation gets a child span of
the request span and a log line with the correlation id, so a failed saga can
be investigated from either side: the aggregated logs or the trace tree.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from microservices.correlationid import CORRELATION_HEADER, CorrelationMiddleware, Request, RequestContext, Response
from microservices.distributedtracing import SequentialIdGenerator, SpanCollector, Tracer, build_trace
from microservices.logaggregation import Aggregator, LogQuery
from microservices.saga import Saga, SagaStatus, SagaStep
from tests.helpers import FakeClock

pytestmark = pytest.mark.integration


def test_failed_saga_shows_compensation_in_logs_and_trace() -> None:
    clock = FakeClock(0)
    collector = SpanCollector()
    logs = Aggregator()
    tracer = Tracer("orders", clock, SequentialIdGenerator(), collector)
    stock = {"book": 5}

    def place_order(request: Request, ctx: RequestContext) -> Response:
        root = tracer.start_span_from_headers("place_order", request.headers)

        def traced(name: str, work: object) -> object:
            def run() -> None:
                span = tracer.start_span(name, root.context())
                clock.advance(10)
                try:
                    work()  # type: ignore[operator]
                except Exception as error:
                    span.set_status("ERROR")
                    ctx.log("ERROR", f"{name} failed", {"reason": str(error)})
                    raise
                finally:
                    span.end()
                ctx.log("INFO", f"{name} done")

            return run

        def reserve() -> None:
            stock["book"] -= 1

        def release() -> None:
            stock["book"] += 1

        def charge() -> None:
            raise RuntimeError("card declined")

        result = Saga([
            SagaStep("reserve_stock", traced("reserve_stock", reserve), traced("undo reserve_stock", release)),
            SagaStep("charge_card", traced("charge_card", charge)),
        ]).run()
        root.set_status("OK" if result.status is SagaStatus.COMPLETED else "ERROR")
        ctx.log("WARN" if result.error else "INFO", f"saga {result.status.value}", {"log": ",".join(result.log)})
        root.end()
        return Response(201 if result.error is None else 409)

    service = CorrelationMiddleware("orders", lambda: "cid-1", clock, logs.ingest).wrap(place_order)
    response = service(Request("POST", "/orders", {CORRELATION_HEADER: "order-req-9"}))

    assert response.status == 409
    assert stock == {"book": 5}
    assert [r.message for r in logs.query(LogQuery(fields={"correlation_id": "order-req-9"}))] == [
        "reserve_stock done", "charge_card failed", "undo reserve_stock done", "saga COMPENSATED"]
    [failure] = logs.query(LogQuery(min_level="ERROR"))
    assert failure.fields["reason"] == "card declined"
    saga_line = logs.query(LogQuery(min_level="WARN", fields={"correlation_id": "order-req-9"}))[-1]
    assert saga_line.fields["log"] == "do:reserve_stock,fail:charge_card,undo:reserve_stock"

    [trace_id] = collector.trace_ids()
    assert build_trace(collector.trace(trace_id)).render() == [
        "orders:place_order 30ms ERROR",
        "  orders:reserve_stock 10ms",
        "  orders:charge_card 10ms ERROR",
        "  orders:undo reserve_stock 10ms",
    ]
