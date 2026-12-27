"""Distributed tracing: follow one request through many services.

Every unit of work is a **span** (trace id, span id, parent id, name, service,
start/end time, attributes, status). All spans of one request share a **trace
id**; each span points at its parent, so the spans form a tree. Services pass
the current position in that tree to each other in the W3C ``traceparent``
header (``00-<32 hex trace id>-<16 hex span id>-<2 hex flags>``).

Finished spans are exported to a :class:`SpanCollector`. :func:`build_trace`
puts one trace back together as a tree, with durations and the critical path
(the chain of calls that finished last).

Time comes from an injected clock (integer milliseconds) and ids from an
injected :class:`IdGenerator`, so every test is deterministic. Behaviour
matches ``fixtures/regression/distributedtracing.json``.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import re
from collections.abc import Callable, MutableMapping
from dataclasses import dataclass, field
from enum import StrEnum
from typing import Protocol

#: Name of the W3C trace-context header.
TRACEPARENT_HEADER = "traceparent"

_LOWER_HEX = re.compile(r"[0-9a-f]+")
_ZERO_TRACE = "0" * 32
_ZERO_SPAN = "0" * 16


class SpanStatus(StrEnum):
    """Outcome of a span. A new span is ``UNSET`` until someone decides."""

    UNSET = "UNSET"
    OK = "OK"
    ERROR = "ERROR"


@dataclass(frozen=True)
class SpanContext:
    """The part of a span that crosses process boundaries."""

    trace_id: str
    span_id: str
    sampled: bool = True


class IdGenerator(Protocol):
    """Source of trace and span ids (random in production, sequential in tests)."""

    def next_trace_id(self) -> str:
        """Return 32 lower-case hex characters, not all zero."""
        ...

    def next_span_id(self) -> str:
        """Return 16 lower-case hex characters, not all zero."""
        ...


class SequentialIdGenerator:
    """Deterministic ids: trace ids 1, 2, ... as 32 hex digits, span ids 1, 2, ... as 16.

    The two counters are independent. Starting at 1 matters: an all-zero id is
    invalid in ``traceparent``.
    """

    def __init__(self) -> None:
        """Start both counters at zero (the first id is 1)."""
        self._trace = 0
        self._span = 0

    def next_trace_id(self) -> str:
        """Return the next trace id."""
        self._trace += 1
        return f"{self._trace:032x}"

    def next_span_id(self) -> str:
        """Return the next span id."""
        self._span += 1
        return f"{self._span:016x}"


@dataclass(frozen=True)
class SpanData:
    """An immutable, finished span: what a collector stores."""

    trace_id: str
    span_id: str
    parent_id: str | None
    name: str
    service: str
    start_ms: int
    end_ms: int
    status: SpanStatus = SpanStatus.UNSET
    attributes: dict[str, str] = field(default_factory=dict)

    def duration_ms(self) -> int:
        """End minus start, in milliseconds."""
        return self.end_ms - self.start_ms


class SpanEndedError(RuntimeError):
    """Raised when a finished span is changed or ended again."""


class SpanCollector:
    """In-memory stand-in for a tracing back end (Jaeger, Zipkin, Tempo...)."""

    def __init__(self) -> None:
        """Start empty."""
        self._spans: list[SpanData] = []

    def export(self, span: SpanData) -> None:
        """Receive one finished span."""
        self._spans.append(span)

    def spans(self) -> list[SpanData]:
        """Every span received, in arrival order (children usually end first)."""
        return list(self._spans)

    def trace(self, trace_id: str) -> list[SpanData]:
        """The spans of one trace, in arrival order."""
        return [s for s in self._spans if s.trace_id == trace_id]

    def trace_ids(self) -> list[str]:
        """Distinct trace ids in the order they were first seen."""
        return list(dict.fromkeys(s.trace_id for s in self._spans))


class Span:
    """A span in progress. Create it with :meth:`Tracer.start_span`."""

    def __init__(
        self,
        context: SpanContext,
        parent_id: str | None,
        name: str,
        service: str,
        clock: Callable[[], int],
        collector: SpanCollector,
    ) -> None:
        """Internal: use :class:`Tracer` instead."""
        self._context = context
        self.parent_id = parent_id
        self.name = name
        self.service = service
        self._clock = clock
        self._collector = collector
        self.start_ms = clock()
        self.end_ms: int | None = None
        self.status = SpanStatus.UNSET
        self.attributes: dict[str, str] = {}

    @property
    def trace_id(self) -> str:
        """The trace this span belongs to."""
        return self._context.trace_id

    @property
    def span_id(self) -> str:
        """This span's own id."""
        return self._context.span_id

    def context(self) -> SpanContext:
        """What to propagate to a child or to another service."""
        return self._context

    def _check_open(self) -> None:
        if self.end_ms is not None:
            raise SpanEndedError(f"span {self.name!r} already ended")

    def set_attribute(self, key: str, value: str) -> None:
        """Attach ``key=value`` (replacing an earlier value). Fails once ended."""
        self._check_open()
        self.attributes[key] = value

    def set_status(self, status: SpanStatus | str) -> None:
        """Set ``UNSET``, ``OK`` or ``ERROR``. Fails once ended or for any other value."""
        self._check_open()
        self.status = SpanStatus(status)  # ValueError for an unknown status

    def end(self) -> SpanData:
        """Finish the span and export it, unless the trace is not sampled.

        An unsampled span still exists and still propagates its context, so
        downstream services make the same decision; it is just never stored.
        """
        self._check_open()
        self.end_ms = self._clock()
        data = SpanData(self.trace_id, self.span_id, self.parent_id, self.name, self.service,
                        self.start_ms, self.end_ms, self.status, dict(self.attributes))
        if self._context.sampled:
            self._collector.export(data)
        return data


class Tracer:
    """Starts spans for one service."""

    def __init__(self, service: str, clock: Callable[[], int], ids: IdGenerator, collector: SpanCollector) -> None:
        """Create a tracer; ``clock`` returns milliseconds."""
        self.service = service
        self._clock = clock
        self._ids = ids
        self._collector = collector

    def start_span(self, name: str, parent: SpanContext | None = None) -> Span:
        """Start a child of ``parent``, or the root of a new trace when ``parent`` is None."""
        if parent is None:
            trace_id, parent_id, sampled = self._ids.next_trace_id(), None, True
        else:
            trace_id, parent_id, sampled = parent.trace_id, parent.span_id, parent.sampled
        context = SpanContext(trace_id, self._ids.next_span_id(), sampled)
        return Span(context, parent_id, name, self.service, self._clock, self._collector)

    def start_span_from_headers(self, name: str, headers: MutableMapping[str, str]) -> Span:
        """Continue the trace in ``headers``; a missing or invalid header starts a new trace.

        Never raises for a bad header: a broken caller must not break this service.
        """
        return self.start_span(name, extract(headers))


def format_traceparent(context: SpanContext) -> str:
    """``00-<trace id>-<span id>-<flags>``, flags ``01`` when sampled."""
    return f"00-{context.trace_id}-{context.span_id}-{'01' if context.sampled else '00'}"


def parse_traceparent(text: str) -> SpanContext | None:
    """Parse a version-00 header; return None when it is invalid in any way.

    Strict on purpose: upper-case hex, all-zero ids and unknown versions are
    rejected, so a garbled header starts a fresh trace instead of gluing
    unrelated requests together.
    """
    if len(text) != 55:
        return None
    parts = text.split("-")
    if [len(p) for p in parts] != [2, 32, 16, 2] or not all(_LOWER_HEX.fullmatch(p) for p in parts):
        return None
    version, trace_id, span_id, flags = parts
    if version != "00" or trace_id == _ZERO_TRACE or span_id == _ZERO_SPAN:
        return None
    return SpanContext(trace_id, span_id, bool(int(flags, 16) & 0x01))


def inject(context: SpanContext, headers: MutableMapping[str, str]) -> MutableMapping[str, str]:
    """Write ``traceparent`` into ``headers`` (dropping other-cased copies) and return them."""
    for key in [k for k in headers if k.lower() == TRACEPARENT_HEADER]:
        del headers[key]
    headers[TRACEPARENT_HEADER] = format_traceparent(context)
    return headers


def extract(headers: MutableMapping[str, str]) -> SpanContext | None:
    """Read ``traceparent`` (header names are case-insensitive)."""
    for key, value in headers.items():
        if key.lower() == TRACEPARENT_HEADER:
            return parse_traceparent(value)
    return None


@dataclass
class TraceNode:
    """One span in a rebuilt trace, with its children in start order."""

    span: SpanData
    children: list[TraceNode] = field(default_factory=list)

    @property
    def duration_ms(self) -> int:
        """The span's duration."""
        return self.span.duration_ms()


class TraceError(ValueError):
    """The spans do not form a trace (empty, mixed, duplicated or cyclic)."""


def _order(spans: list[SpanData]) -> list[SpanData]:
    # Start time first; the span id makes the order total, so every language agrees.
    return sorted(spans, key=lambda s: (s.start_ms, s.span_id))


class TraceTree:
    """A trace rebuilt from its spans. Build it with :func:`build_trace`."""

    def __init__(self, roots: list[TraceNode]) -> None:
        """Internal: use :func:`build_trace`."""
        self._roots = roots

    def roots(self) -> list[TraceNode]:
        """Top-level nodes: the real root plus any orphans, in start order."""
        return list(self._roots)

    def render(self) -> list[str]:
        """A text waterfall: ``service:name 12ms``, two spaces per level."""
        lines: list[str] = []

        def walk(node: TraceNode, depth: int) -> None:
            suffix = " ERROR" if node.span.status is SpanStatus.ERROR else ""
            lines.append(f"{'  ' * depth}{node.span.service}:{node.span.name} {node.duration_ms}ms{suffix}")
            for child in node.children:
                walk(child, depth + 1)

        for root in self._roots:
            walk(root, 0)
        return lines

    def critical_path(self) -> list[TraceNode]:
        """From the first root, follow the child that finished last until a leaf.

        Of children that ran at the same time, that is the one the parent waited
        for. Children that ran one after another all took their share, and this
        simple path names only the last. Ties keep the earlier child.
        """
        path = [self._roots[0]]
        while path[-1].children:
            best = path[-1].children[0]
            for child in path[-1].children[1:]:
                if child.span.end_ms > best.span.end_ms:
                    best = child
            path.append(best)
        return path


def build_trace(spans: list[SpanData]) -> TraceTree:
    """Rebuild the tree of one trace.

    A span whose parent is missing from ``spans`` becomes an extra root
    (its parent's service may simply not have reported yet).

    Raises:
        TraceError: no spans, spans from several traces, a duplicated span id,
            or a cycle (spans not reachable from any root).
    """
    if not spans:
        raise TraceError("no spans")
    if len({s.trace_id for s in spans}) != 1:
        raise TraceError("spans belong to more than one trace")
    ids = {s.span_id for s in spans}
    if len(ids) != len(spans):
        raise TraceError("duplicate span id")
    children: dict[str, list[SpanData]] = {}
    for span in spans:
        if span.parent_id is not None and span.parent_id in ids:
            children.setdefault(span.parent_id, []).append(span)
    reached = 0

    def node(span: SpanData) -> TraceNode:
        nonlocal reached
        reached += 1
        return TraceNode(span, [node(c) for c in _order(children.get(span.span_id, []))])

    roots = [node(s) for s in _order([s for s in spans if s.parent_id is None or s.parent_id not in ids])]
    if reached != len(spans):
        # Every span has a parent inside the set, yet some were never reached:
        # they point at each other in a loop.
        raise TraceError("cycle in parent ids")
    return TraceTree(roots)


def main() -> None:
    """Demo: one request traced across a gateway and two services, rebuilt as a waterfall.

    Ids are sequential and time is a fake millisecond clock, so the output is deterministic.

    Run from ``designpatterns/python``::

        python3 -m microservices.distributedtracing.tracing
    """
    print("== Distributed tracing ==")
    now = [0]
    ids = SequentialIdGenerator()
    collector = SpanCollector()

    def tracer(service: str) -> Tracer:
        return Tracer(service, lambda: now[0], ids, collector)

    gateway, orders, payments = tracer("gateway"), tracer("orders"), tracer("payments")

    root = gateway.start_span("GET /checkout")
    # The context crosses the "network" as a W3C traceparent header.
    headers = inject(root.context(), {})
    print(f"gateway -> orders headers {headers}")
    now[0] = 5
    order_span = orders.start_span_from_headers("create order", headers)
    order_span.set_attribute("order.id", "o-1")
    now[0] = 10
    pay_span = payments.start_span_from_headers("charge card", inject(order_span.context(), {}))
    now[0] = 45
    pay_span.set_status(SpanStatus.ERROR)
    pay_span.end()
    now[0] = 50
    order_span.set_status(SpanStatus.OK)
    order_span.end()
    now[0] = 60
    root.end()
    print(f"one trace id for all three spans -> {collector.trace_ids()}")
    tree = build_trace(collector.trace(root.trace_id))
    print("waterfall ->")
    for line in tree.render():
        print(f"  {line}")
    print(f"critical path -> {[f'{n.span.service}:{n.span.name}' for n in tree.critical_path()]}")
    # A broken header must not break the request: the service starts a new trace instead.
    fresh = orders.start_span_from_headers("create order", {TRACEPARENT_HEADER: "garbage"})
    print(f"invalid traceparent -> new trace {fresh.trace_id != root.trace_id}; "
          f"parse_traceparent('garbage') -> {parse_traceparent('garbage')}")
    try:
        root.set_attribute("late", "yes")
    except SpanEndedError as exc:
        print(f"set_attribute on an ended span -> error: {exc}")
    try:
        build_trace([])
    except TraceError as exc:
        print(f"build_trace([]) -> error: {exc}")


if __name__ == "__main__":
    main()
