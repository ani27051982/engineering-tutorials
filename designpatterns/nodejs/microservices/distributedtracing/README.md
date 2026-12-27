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

- `Tracer.startSpan(name, parent)` joins the parent's trace (trace id and
  sampled flag copied, `parentId = parent.spanId`) or, without a parent,
  starts a new trace. Ids come from an injected `IdGenerator`, the start time
  from an injected clock (milliseconds).
- `inject(context, headers)` writes `traceparent`; `extract(headers)` reads it.
  `startSpanFromHeaders` continues the caller's trace, and a missing or
  **invalid header starts a new trace** instead of failing.
- `Span.end()` stamps the end time and exports a frozen `SpanData` to the
  `SpanCollector`, but only when the trace is sampled. An unsampled span still
  propagates its context so every service makes the same decision.
- `buildTrace(spans)` rebuilds the tree: children ordered by start time then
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

Module `microservices/distributedtracing/distributed-tracing.js`.

| Export | Meaning |
|---|---|
| `new Tracer({ service, clock, ids, collector })` | `startSpan(name, parent = null)`, `startSpanFromHeaders(name, headers)` |
| `Span` | `setAttribute(key, value)`, `setStatus(status)`, `end() -> SpanData`, `context()`, `traceId`, `spanId`, `parentId`, `status` |
| `SpanContext` | Plain frozen object `{ traceId, spanId, sampled }`: what crosses the wire |
| `spanData({...})` / `durationMs(span)` | Builds a frozen finished span; its duration |
| `SpanStatus` | `UNSET`, `OK`, `ERROR` |
| `SequentialIdGenerator` | `nextTraceId()`, `nextSpanId()`; ids 1, 2, ... in hex (any object with these two methods is an id generator) |
| `SpanCollector` | `export(span)`, `spans()`, `trace(traceId)`, `traceIds()` |
| `TRACEPARENT_HEADER`, `formatTraceparent(ctx)`, `parseTraceparent(text)` | Header codec; parse returns `null` when invalid |
| `inject(ctx, headers)` / `extract(headers)` | Write / read the `traceparent` header (case-insensitive) |
| `buildTrace(spans) -> TraceTree` | `roots()`, `render()`, `criticalPath()` (nodes `{ span, children, durationMs }`) |
| `SpanEndedError`, `TraceError` | Changing an ended span; spans that do not form a trace |

## Usage

```js
import {
  SequentialIdGenerator, SpanCollector, Tracer, buildTrace, inject,
} from './microservices/distributedtracing/distributed-tracing.js';

const clock = { now: 0 };
const collector = new SpanCollector();
const ids = new SequentialIdGenerator();
const gateway = new Tracer({ service: 'gateway', clock: () => clock.now, ids, collector });
const orders = new Tracer({ service: 'orders', clock: () => clock.now, ids, collector });

const root = gateway.startSpan('GET /checkout');
const headers = inject(root.context(), {}); // sent with the HTTP call
const child = orders.startSpanFromHeaders('POST /orders', headers);
clock.now = 30;
child.end();
clock.now = 32;
root.end();

const tree = buildTrace(collector.trace(root.traceId));
tree.render();       // ['gateway:GET /checkout 32ms', '  orders:POST /orders 30ms']
tree.criticalPath(); // the gateway node, then the orders node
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

## How to run

`distributed-tracing.js` ends with a `main()` that demonstrates the pattern step by step;
run the file directly from the language folder (importing it does not run the
demo):

```bash
cd designpatterns/nodejs
node microservices/distributedtracing/distributed-tracing.js
```
