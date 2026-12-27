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

Module `designpatterns::microservices::distributedtracing`.

```rust
pub const TRACEPARENT_HEADER: &str = "traceparent";
pub type Clock = Rc<dyn Fn() -> u64>;
pub enum SpanStatus { Unset, Ok, Error }        // as_str() "OK"; parse() -> Result<_, TraceError>
pub struct SpanContext { pub trace_id: String, pub span_id: String, pub sampled: bool }
pub trait IdGenerator { fn next_trace_id(&self) -> String; fn next_span_id(&self) -> String; }
impl SequentialIdGenerator { pub fn new() -> Self }  // ids 1, 2, ... in hex

impl Tracer {
    pub fn new(service: &str, clock: Clock, ids: Rc<dyn IdGenerator>, collector: Rc<SpanCollector>) -> Self;
    pub fn start_span(&self, name: &str, parent: Option<&SpanContext>) -> Span;  // None: new trace
    pub fn start_span_from_headers(&self, name: &str, headers: &BTreeMap<String, String>) -> Span;
}
impl Span {
    pub fn set_attribute(&mut self, key: &str, value: &str) -> Result<(), TraceError>; // SpanEnded
    pub fn set_status(&mut self, status: SpanStatus) -> Result<(), TraceError>;      // SpanEnded
    pub fn end(&mut self) -> Result<SpanData, TraceError>;   // SpanEnded on a second call
    pub fn context(&self) -> &SpanContext;   // also trace_id(), span_id(), parent_id(), name(), status()
}
pub struct SpanData { trace_id, span_id, parent_id: Option<String>, name, service,
                      start_ms: u64, end_ms: u64, status, attributes: BTreeMap<String, String> }
impl SpanCollector { new, export, spans, trace(trace_id), trace_ids }

pub fn format_traceparent(ctx: &SpanContext) -> String;
pub fn parse_traceparent(text: &str) -> Option<SpanContext>;
pub fn inject(ctx: &SpanContext, headers: &mut BTreeMap<String, String>);
pub fn extract(headers: &BTreeMap<String, String>) -> Option<SpanContext>;

pub fn build_trace(spans: &[SpanData]) -> Result<TraceTree, TraceError>;
// EmptyTrace, MixedTraces, DuplicateSpanId(id), Cycle
impl TraceTree { roots() -> &[TraceNode], render() -> Vec<String>, critical_path() -> Vec<&TraceNode> }
pub struct TraceNode { pub span: SpanData, pub children: Vec<TraceNode> }
```

Clocks, id generators and the collector are shared with `Rc` (and interior
mutability inside), like the other in-process microservice lessons, which
are all single-threaded.

## Usage

```rust
use std::cell::Cell;
use std::collections::BTreeMap;
use std::rc::Rc;
use designpatterns::microservices::distributedtracing::*;

let now = Rc::new(Cell::new(0u64));
let clock: Clock = { let now = now.clone(); Rc::new(move || now.get()) };
let collector = Rc::new(SpanCollector::new());
let ids: Rc<dyn IdGenerator> = Rc::new(SequentialIdGenerator::new());
let gateway = Tracer::new("gateway", clock.clone(), ids.clone(), collector.clone());
let orders = Tracer::new("orders", clock, ids, collector.clone());

let mut root = gateway.start_span("GET /checkout", None);
let mut headers = BTreeMap::new();
inject(root.context(), &mut headers); // sent with the HTTP call
let mut child = orders.start_span_from_headers("POST /orders", &headers);
now.set(30);
child.end().unwrap();
now.set(32);
root.end().unwrap();

let tree = build_trace(&collector.trace(root.trace_id())).unwrap();
assert_eq!(tree.render(), vec!["gateway:GET /checkout 32ms", "  orders:POST /orders 30ms"]);
```

Compute the response first and call `end()` once after the branches (see
`tests/integration/observability_stack.rs`), so no path skips it.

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
- Forgetting to end a span on the error path (every early `return` and `?` needs its own `end()`), so the
  trace shows a hole exactly where the failure was.

## How to run

Run this lesson's demo, which builds the pattern on a small example and
prints each step, from the Rust folder:

```bash
cd designpatterns/rust
cargo run --example microservices_distributedtracing
```

Rust can't put `main` in a library file, so the demo is
[`demo.rs`](demo.rs) next to the lesson, registered as an `[[example]]`
in `Cargo.toml`.
