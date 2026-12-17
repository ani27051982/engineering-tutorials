"""Regression: every case in fixtures/regression/distributedtracing.json.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from microservices.distributedtracing import (
    SequentialIdGenerator,
    Span,
    SpanCollector,
    SpanData,
    SpanEndedError,
    SpanStatus,
    TraceError,
    Tracer,
    build_trace,
    format_traceparent,
    inject,
    parse_traceparent,
)
from tests.fixture_loader import load_fixture
from tests.helpers import FakeClock

pytestmark = pytest.mark.regression

FIXTURE = load_fixture("distributedtracing")


@pytest.mark.parametrize("case", FIXTURE["traceparent"], ids=lambda c: c["name"])
def test_traceparent_case(case: dict[str, Any]) -> None:
    ctx = parse_traceparent(case["header"])
    assert (None if ctx is None else format_traceparent(ctx)) == case["expected"]


def collected_line(s: SpanData) -> str:
    line = f"{s.span_id} {s.parent_id or '-'} {s.service}:{s.name} {s.start_ms}..{s.end_ms} {s.status.value}"
    return line + "".join(f" {k}={v}" for k, v in sorted(s.attributes.items()))


class World:
    """One script: shared clock, ids and collector; one tracer per service."""

    def __init__(self) -> None:
        self.clock = FakeClock()
        self.ids = SequentialIdGenerator()
        self.collector = SpanCollector()
        self.tracers: dict[str, Tracer] = {}
        self.spans: dict[str, Span] = {}

    def tracer(self, service: str) -> Tracer:
        if service not in self.tracers:
            self.tracers[service] = Tracer(service, self.clock, self.ids, self.collector)
        return self.tracers[service]

    def started(self, handle: str, span: Span) -> str:
        self.spans[handle] = span
        return format_traceparent(span.context())

    def run(self, op: list[Any]) -> Any:
        kind, *args = op
        if kind == "advance":
            self.clock.advance(args[0])
            return None
        if kind == "start":
            h, service, name, parent = args
            ctx = None if parent is None else self.spans[parent].context()
            return self.started(h, self.tracer(service).start_span(name, ctx))
        if kind == "start_via_header":
            h, service, name, parent = args
            headers = inject(self.spans[parent].context(), {})
            return self.started(h, self.tracer(service).start_span_from_headers(name, headers))
        if kind == "start_from_header":
            h, service, name, header = args
            headers = {} if header is None else {"traceparent": header}
            return self.started(h, self.tracer(service).start_span_from_headers(name, headers))
        if kind == "collected":
            return [collected_line(s) for s in self.collector.spans()]
        span = self.spans[args[0]]
        if kind in ("tree", "critical_path"):
            tree = build_trace(self.collector.trace(span.trace_id))
            if kind == "tree":
                return tree.render()
            return [f"{n.span.service}:{n.span.name}" for n in tree.critical_path()]
        try:
            if kind == "attr":
                span.set_attribute(args[1], args[2])
            elif kind == "status":
                span.set_status(args[1])
            elif kind == "end":
                span.end()
            else:
                raise AssertionError(f"unknown op {kind}")
        except (SpanEndedError, ValueError):
            return "error"
        return None


@pytest.mark.parametrize("case", FIXTURE["scripts"], ids=lambda c: c["name"])
def test_script_case(case: dict[str, Any]) -> None:
    world = World()
    assert [world.run(op) for op in case["ops"]] == case["expected"]


@pytest.mark.parametrize("case", FIXTURE["trees"], ids=lambda c: c["name"])
def test_tree_case(case: dict[str, Any]) -> None:
    spans = [SpanData(s["trace_id"], s["span_id"], s["parent_id"], s["name"], s["service"], s["start_ms"],
                      s["end_ms"], SpanStatus(s["status"])) for s in case["spans"]]
    if case["expected"] == "error":
        with pytest.raises(TraceError):
            build_trace(spans)
        return
    tree = build_trace(spans)
    assert tree.render() == case["expected"]["tree"]
    assert [f"{n.span.service}:{n.span.name}" for n in tree.critical_path()] == case["expected"]["critical_path"]
