"""Unit tests for distributed tracing (microservices/distributedtracing).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from microservices.distributedtracing import (
    TRACEPARENT_HEADER,
    SequentialIdGenerator,
    SpanCollector,
    SpanContext,
    SpanData,
    SpanEndedError,
    SpanStatus,
    TraceError,
    Tracer,
    build_trace,
    extract,
    format_traceparent,
    inject,
    parse_traceparent,
)
from tests.helpers import FakeClock

pytestmark = pytest.mark.unit

TRACE = "4bf92f3577b34da6a3ce929d0e0e4736"
SPAN = "00f067aa0ba902b7"


def world() -> tuple[FakeClock, SequentialIdGenerator, SpanCollector]:
    return FakeClock(), SequentialIdGenerator(), SpanCollector()


def test_sequential_ids_have_w3c_lengths_and_start_at_one() -> None:
    ids = SequentialIdGenerator()
    assert ids.next_trace_id() == "0" * 31 + "1"
    assert ids.next_span_id() == "0" * 15 + "1"
    assert ids.next_span_id() == "0" * 15 + "2"
    assert ids.next_trace_id() == "0" * 31 + "2"


def test_root_span_starts_a_new_sampled_trace() -> None:
    clock, ids, collector = world()
    clock.advance(10)
    span = Tracer("gateway", clock, ids, collector).start_span("GET /checkout")
    assert span.parent_id is None
    assert span.context() == SpanContext("0" * 31 + "1", "0" * 15 + "1", True)
    assert span.start_ms == 10
    assert span.status is SpanStatus.UNSET


def test_child_span_joins_the_parent_trace() -> None:
    clock, ids, collector = world()
    tracer = Tracer("gateway", clock, ids, collector)
    root = tracer.start_span("root")
    child = tracer.start_span("child", root.context())
    assert child.trace_id == root.trace_id
    assert child.parent_id == root.span_id
    assert child.span_id != root.span_id


def test_end_exports_an_immutable_copy_with_duration() -> None:
    clock, ids, collector = world()
    span = Tracer("orders", clock, ids, collector).start_span("POST /orders")
    span.set_attribute("order_id", "42")
    span.set_attribute("order_id", "43")  # later value wins
    span.set_status("OK")
    clock.advance(25)
    data = span.end()
    assert collector.spans() == [data]
    assert data.duration_ms() == 25
    assert data.attributes == {"order_id": "43"}
    assert data.status is SpanStatus.OK
    assert data.service == "orders"


def test_ended_span_rejects_changes_and_second_end() -> None:
    clock, ids, collector = world()
    span = Tracer("s", clock, ids, collector).start_span("x")
    span.end()
    with pytest.raises(SpanEndedError):
        span.end()
    with pytest.raises(SpanEndedError):
        span.set_attribute("k", "v")
    with pytest.raises(SpanEndedError):
        span.set_status(SpanStatus.ERROR)
    assert len(collector.spans()) == 1


def test_unknown_status_is_rejected() -> None:
    clock, ids, collector = world()
    span = Tracer("s", clock, ids, collector).start_span("x")
    with pytest.raises(ValueError):
        span.set_status("BROKEN")


def test_unsampled_span_propagates_but_is_not_exported() -> None:
    clock, ids, collector = world()
    tracer = Tracer("orders", clock, ids, collector)
    span = tracer.start_span("x", SpanContext(TRACE, SPAN, sampled=False))
    child = tracer.start_span("y", span.context())
    assert child.context().sampled is False
    child.end()
    span.end()
    assert collector.spans() == []


@pytest.mark.parametrize(
    ("header", "expected"),
    [
        (f"00-{TRACE}-{SPAN}-01", SpanContext(TRACE, SPAN, True)),
        (f"00-{TRACE}-{SPAN}-00", SpanContext(TRACE, SPAN, False)),
        (f"00-{TRACE}-{SPAN}-03", SpanContext(TRACE, SPAN, True)),
        (f"00-{TRACE.upper()}-{SPAN}-01", None),
        (f"00-{'0' * 32}-{SPAN}-01", None),
        (f"00-{TRACE}-{'0' * 16}-01", None),
        (f"01-{TRACE}-{SPAN}-01", None),
        (f"00-{TRACE}-{SPAN}-0g", None),
        (f"00-{TRACE}-{SPAN}-01 ", None),
        ("", None),
    ],
)
def test_parse_traceparent(header: str, expected: SpanContext | None) -> None:
    assert parse_traceparent(header) == expected


def test_format_and_parse_round_trip() -> None:
    ctx = SpanContext(TRACE, SPAN, False)
    assert format_traceparent(ctx) == f"00-{TRACE}-{SPAN}-00"
    assert parse_traceparent(format_traceparent(ctx)) == ctx


def test_inject_replaces_other_cased_header_and_extract_ignores_case() -> None:
    headers = {"TraceParent": "stale", "accept": "json"}
    inject(SpanContext(TRACE, SPAN), headers)
    assert headers == {TRACEPARENT_HEADER: f"00-{TRACE}-{SPAN}-01", "accept": "json"}
    assert extract({"TRACEPARENT": f"00-{TRACE}-{SPAN}-01"}) == SpanContext(TRACE, SPAN)
    assert extract({}) is None


def test_start_span_from_headers_continues_or_restarts() -> None:
    clock, ids, collector = world()
    tracer = Tracer("orders", clock, ids, collector)
    joined = tracer.start_span_from_headers("a", {"traceparent": f"00-{TRACE}-{SPAN}-01"})
    assert (joined.trace_id, joined.parent_id) == (TRACE, SPAN)
    fresh = tracer.start_span_from_headers("b", {"traceparent": "garbage"})
    assert fresh.parent_id is None
    assert fresh.trace_id != TRACE


def data(span_id: str, parent: str | None, name: str, start: int, end: int, trace: str = TRACE) -> SpanData:
    return SpanData(trace, span_id, parent, name, "svc", start, end)


def test_build_trace_nests_children_in_start_order() -> None:
    tree = build_trace([data("c", "a", "late", 5, 9), data("a", None, "root", 0, 10), data("b", "a", "early", 1, 3)])
    assert tree.render() == ["svc:root 10ms", "  svc:early 2ms", "  svc:late 4ms"]
    assert [n.span.name for n in tree.critical_path()] == ["root", "late"]
    assert tree.roots()[0].duration_ms == 10


def test_orphan_becomes_an_extra_root() -> None:
    tree = build_trace([data("b", "missing", "orphan", 2, 3), data("a", None, "root", 0, 10)])
    assert [n.span.name for n in tree.roots()] == ["root", "orphan"]


def test_error_status_is_shown_in_render() -> None:
    span = SpanData(TRACE, "a", None, "pay", "payments", 0, 4, SpanStatus.ERROR)
    assert build_trace([span]).render() == ["payments:pay 4ms ERROR"]


@pytest.mark.parametrize(
    "spans",
    [
        [],
        [data("a", None, "x", 0, 1), data("a", None, "y", 0, 1)],
        [data("a", None, "x", 0, 1), data("b", None, "y", 0, 1, trace="f" * 32)],
        [data("a", None, "x", 0, 9), data("b", "c", "y", 1, 2), data("c", "b", "z", 1, 2)],
    ],
    ids=["empty", "duplicate id", "two traces", "cycle"],
)
def test_build_trace_rejects_bad_input(spans: list[SpanData]) -> None:
    with pytest.raises(TraceError):
        build_trace(spans)


def test_collector_groups_by_trace_in_first_seen_order() -> None:
    clock, ids, collector = world()
    tracer = Tracer("s", clock, ids, collector)
    first, second = tracer.start_span("one"), tracer.start_span("two")
    second.end()
    first.end()
    assert collector.trace_ids() == [second.trace_id, first.trace_id]
    assert [s.name for s in collector.trace(first.trace_id)] == ["one"]
