# Distributed Tracing

**Follow one request through many services as a tree of timed spans.** Each
unit of work is a *span*; all spans of one request share a *trace id*, and
each span points at its parent. Services pass their position in the tree to
each other in the W3C `traceparent` header, and a collector receives the
finished spans so the whole trace can be rebuilt.

Behaviour matches `fixtures/regression/distributedtracing.json`; the exact
rules are in `designpatterns/contracts/microservices_observability.md`.

## How it works

```text
gateway  GET /checkout   |=========================================| 47ms
orders   POST /orders       |=====================================|  44ms
payments POST /payments          |==============================|    40ms ERROR

traceparent: 00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01
             ^^ version  ^^ trace id (32 hex)     ^^ span id (16)  ^^ flags (bit 0 = sampled)
```

- `Tracer.start_span(name, parent)` joins the parent's trace (trace id and
  sampled flag copied, `parent_id = parent.span_id`) or, without a parent,
  starts a new trace. Ids come from an injected `IdGenerator`, the start time
  from an injected clock (milliseconds).
- `inject(context, headers)` writes `traceparent`; `extract(headers)` reads it.
  `start_span_from_headers` continues the caller's trace, and a missing or
  **invalid header starts a new trace** instead of failing.
- `Span.end()` stamps the end time and exports a frozen `SpanData` to the
  `SpanCollector`, but only when the trace is sampled. An unsampled span still
  propagates its context so every service makes the same decision.
- `build_trace(spans)` rebuilds the tree: children ordered by start time then
  span id; a span whose parent never arrived becomes an extra root (an orphan).
  `render()` prints a waterfall, `critical_path()` follows the child that
  finished last at every level.

## When to use

- A request crosses several services and you need to know where the time went
  or which hop failed.
- Latency problems that only show up end to end (a slow call hidden behind a
  fast one, retries, fan-out).

## Trade-offs

- Pro: one picture of the whole request, across process boundaries.
- Pro: the critical path tells you where to look first: of calls that ran at
  the same time, speeding up one that is off the path changes nothing. Calls
  made one after another all count, and this simple path names only the last.
- Con: every service must propagate the header, including through queues and
  thread pools; one service that drops it splits the trace in two.
- Con: storing every span is expensive, so real systems sample. Sampling must be
  decided once at the root and propagated, or traces arrive with holes.
- Con: clocks on different machines disagree, so a child can seem to start
  before its parent; Jaeger, for example, can shift such spans to fit. This
  lesson uses one injected clock.

## API

| Member | Meaning |
|---|---|
| `Tracer(service, clock, ids, collector)` | `start_span(name, parent=None)`, `start_span_from_headers(name, headers)` |
| `Span` | `set_attribute(key, value)`, `set_status(status)`, `end() -> SpanData`, `context()`, `trace_id`, `span_id` |
| `SpanContext(trace_id, span_id, sampled)` | What crosses the wire (frozen) |
| `SpanData(...)` | Finished span; `duration_ms()` |
| `SpanStatus` | `UNSET`, `OK`, `ERROR` |
| `IdGenerator` / `SequentialIdGenerator` | `next_trace_id()`, `next_span_id()`; ids 1, 2, ... in hex |
| `SpanCollector` | `export(span)`, `spans()`, `trace(trace_id)`, `trace_ids()` |
| `format_traceparent(ctx)` / `parse_traceparent(text)` | Header codec; parse returns `None` when invalid |
| `inject(ctx, headers)` / `extract(headers)` | Write / read the `traceparent` header (case-insensitive) |
| `build_trace(spans) -> TraceTree` | `roots()`, `render()`, `critical_path()`; raises `TraceError` |
| `SpanEndedError`, `TraceError` | Changing an ended span; spans that do not form a trace |

## Usage

```python
from microservices.distributedtracing import (
    SequentialIdGenerator, SpanCollector, Tracer, build_trace, inject)

now = [0]
collector = SpanCollector()
ids = SequentialIdGenerator()
gateway = Tracer("gateway", lambda: now[0], ids, collector)
orders = Tracer("orders", lambda: now[0], ids, collector)

root = gateway.start_span("GET /checkout")
headers = inject(root.context(), {})          # sent with the HTTP call
child = orders.start_span_from_headers("POST /orders", headers)
now[0] = 30
child.end()
now[0] = 32
root.end()

tree = build_trace(collector.trace(root.trace_id))
assert tree.render() == ["gateway:GET /checkout 32ms", "  orders:POST /orders 30ms"]
assert [n.span.name for n in tree.critical_path()] == ["GET /checkout", "POST /orders"]
```

## Common mistakes

- Creating a new trace in every service because the header was not forwarded
  (or was dropped by a proxy or a message queue).
- Accepting any `traceparent`: upper-case hex, all-zero ids and version `ff`
  must be rejected, or garbage glues unrelated requests together. This lesson
  rejects every version but `00`; W3C asks real tracers to read the first four
  fields of a higher version as if it were `00`.
- Failing the request on a bad header. Tracing must never break business
  traffic; start a new trace instead.
- Deciding sampling again in each service instead of honouring the flag.
- Forgetting to end a span on the error path (use `try`/`finally`), so the
  trace shows a hole exactly where the failure was.

## How to run

The `main()` at the end of [tracing.py](tracing.py) is a runnable demo (one
request traced across a gateway and two services, rebuilt as a waterfall); run
it from the language folder:

```bash
cd designpatterns/python
python3 -m microservices.distributedtracing.tracing
```
