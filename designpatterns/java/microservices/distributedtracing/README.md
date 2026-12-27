# Distributed Tracing

**Follow one request through many services as a tree of timed spans.** Each
unit of work is a *span*; all spans of one request share a *trace id*, and
each span points at its parent. Services pass their position in the tree to
each other in the W3C `traceparent` header, and a collector receives the
finished spans so the whole trace can be rebuilt.

Behaviour matches `fixtures/regression/distributedtracing.json`; the exact
rules are in `designpatterns/contracts/microservices_observability.md`.

## How to run

`Tracer.java` has a `main` that runs this lesson on a small example and prints one line per step: a gateway span calls two services, the span context travels in a W3C `traceparent` header, every service exports its spans to one collector, and the spans are rebuilt into a tree with its critical path. Also shows a malformed header (a new trace is started) and ending a span twice.
Run it from the language folder:

```bash
cd designpatterns/java
make run CLASS=microservices.distributedtracing.Tracer
# or without make:
mvn -q compile && java -cp target/classes microservices.distributedtracing.Tracer
```

## How it works

```text
gateway  GET /checkout   |=========================================| 47ms
orders   POST /orders       |=====================================|  44ms
payments POST /payments          |==============================|    40ms ERROR

traceparent: 00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01
             ^^ version  ^^ trace id (32 hex)     ^^ span id (16)  ^^ flags (bit 0 = sampled)
```

- `Tracer.startSpan(name, parent)` joins the parent's trace (trace id and
  sampled flag copied, `parentId = parent.spanId`) or, without a parent,
  starts a new trace. Ids come from an injected `IdGenerator`, the start time
  from an injected clock (milliseconds).
- `Propagation.inject(context, headers)` writes `traceparent`; `Propagation.extract(headers)` reads it.
  `startSpanFromHeaders` continues the caller's trace, and a missing or
  **invalid header starts a new trace** instead of failing.
- `Span.end()` stamps the end time and exports a frozen `SpanData` to the
  `SpanCollector`, but only when the trace is sampled. An unsampled span still
  propagates its context so every service makes the same decision.
- `TraceTree.buildTrace(spans)` rebuilds the tree: children ordered by start time then
  span id; a span whose parent never arrived becomes an extra root (an orphan).
  `render()` prints a waterfall, `criticalPath()` follows the child that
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

Package `microservices.distributedtracing`.

| Member | Meaning |
|---|---|
| `Tracer(service, LongSupplier clock, IdGenerator ids, SpanCollector collector)` | `startSpan(name)`, `startSpan(name, parent)`, `startSpanFromHeaders(name, headers)` |
| `Span` | `setAttribute(key, value)`, `setStatus(status)`, `end() -> SpanData`, `context()`, `traceId()`, `spanId()` |
| `SpanContext(traceId, spanId, sampled)` | Record; what crosses the wire |
| `SpanData(...)` | Record for a finished span; `durationMs()` |
| `SpanStatus` | `UNSET`, `OK`, `ERROR` |
| `IdGenerator` / `SequentialIdGenerator` | `nextTraceId()`, `nextSpanId()`; ids 1, 2, ... in hex |
| `SpanCollector` | `export(span)`, `spans()`, `trace(traceId)`, `traceIds()` |
| `Propagation` | `TRACEPARENT_HEADER`, `formatTraceparent(ctx)`, `parseTraceparent(text) -> Optional`, `inject(ctx, headers)`, `extract(headers) -> Optional` |
| `TraceTree.buildTrace(spans)` | `roots()`, `render()`, `criticalPath()` (lists of `TraceNode(span, children)`) |
| `SpanEndedException`, `TraceException` | Changing an ended span; spans that do not form a trace |

## Usage

```java
long[] now = {0};
SpanCollector collector = new SpanCollector();
IdGenerator ids = new SequentialIdGenerator();
Tracer gateway = new Tracer("gateway", () -> now[0], ids, collector);
Tracer orders = new Tracer("orders", () -> now[0], ids, collector);

Span root = gateway.startSpan("GET /checkout");
Map<String, String> headers = Propagation.inject(root.context(), new HashMap<>()); // sent with the call
Span child = orders.startSpanFromHeaders("POST /orders", headers);
now[0] = 30;
child.end();
now[0] = 32;
root.end();

TraceTree tree = TraceTree.buildTrace(collector.trace(root.traceId()));
// tree.render()       -> ["gateway:GET /checkout 32ms", "  orders:POST /orders 30ms"]
// tree.criticalPath() -> the gateway span, then the orders span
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
- Forgetting to end a span on the error path (end it in a `finally` block), so the
  trace shows a hole exactly where the failure was.
