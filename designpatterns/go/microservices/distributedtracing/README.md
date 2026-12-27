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

- `Tracer.StartSpan(name, parent)` joins the parent's trace (trace id and
  sampled flag copied, `ParentID = parent.SpanID`) or, without a parent,
  starts a new trace. Ids come from an injected `IdGenerator`, the start time
  from an injected clock (milliseconds).
- `Inject(context, headers)` writes `traceparent`; `Extract(headers)` reads it.
  `StartSpanFromHeaders` continues the caller's trace, and a missing or
  **invalid header starts a new trace** instead of failing.
- `Span.End()` stamps the end time and exports a frozen `SpanData` to the
  `SpanCollector`, but only when the trace is sampled. An unsampled span still
  propagates its context so every service makes the same decision.
- `BuildTrace(spans)` rebuilds the tree: children ordered by start time then
  span id; a span whose parent never arrived becomes an extra root (an orphan).
  `Render()` prints a waterfall, `CriticalPath()` follows the child that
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

Package `tutorials/designpatterns/microservices/distributedtracing`.

```go
const TraceparentHeader = "traceparent"
type SpanStatus string            // StatusUnset, StatusOK, StatusError
type SpanContext struct{ TraceID, SpanID string; Sampled bool }
type IDGenerator interface{ NextTraceID() string; NextSpanID() string }
func NewSequentialIDGenerator() *SequentialIDGenerator // ids 1, 2, ... in hex

func NewTracer(service string, clock Clock, ids IDGenerator, collector *SpanCollector) *Tracer
func (t *Tracer) StartSpan(name string, parent *SpanContext) *Span   // nil parent: new trace
func (t *Tracer) StartSpanFromHeaders(name string, headers map[string]string) *Span

func (s *Span) SetAttribute(key, value string) error  // ErrSpanEnded
func (s *Span) SetStatus(status SpanStatus) error     // ErrSpanEnded, ErrUnknownStatus
func (s *Span) End() (SpanData, error)                // ErrSpanEnded on a second call
func (s *Span) Context() SpanContext                  // also TraceID(), SpanID(), ParentID(), Name()

type SpanData struct{ TraceID, SpanID, ParentID, Name, Service string; StartMs, EndMs int64; Status SpanStatus; Attributes map[string]string }
func (s SpanData) DurationMs() int64                  // ParentID is "" for a root

func NewSpanCollector() *SpanCollector                // Export, Spans, Trace(traceID), TraceIDs

func FormatTraceparent(ctx SpanContext) string
func ParseTraceparent(text string) (SpanContext, bool)
func Inject(ctx SpanContext, headers map[string]string) map[string]string
func Extract(headers map[string]string) (SpanContext, bool)

func BuildTrace(spans []SpanData) (*TraceTree, error) // errors wrap ErrTrace
func (t *TraceTree) Roots() []*TraceNode              // TraceNode{Span, Children}
func (t *TraceTree) Render() []string
func (t *TraceTree) CriticalPath() []*TraceNode
```

## Usage

```go
var now int64
clock := func() int64 { return now }
collector := distributedtracing.NewSpanCollector()
ids := distributedtracing.NewSequentialIDGenerator()
gateway := distributedtracing.NewTracer("gateway", clock, ids, collector)
orders := distributedtracing.NewTracer("orders", clock, ids, collector)

root := gateway.StartSpan("GET /checkout", nil)
headers := distributedtracing.Inject(root.Context(), nil) // sent with the HTTP call
child := orders.StartSpanFromHeaders("POST /orders", headers)
now = 30
child.End()
now = 32
root.End()

tree, _ := distributedtracing.BuildTrace(collector.Trace(root.TraceID()))
fmt.Println(tree.Render()) // [gateway:GET /checkout 32ms   orders:POST /orders 30ms]
```

`defer span.End()` right after starting a span is the simplest way to make
sure the error paths end it too (see `tests/integration/observability_stack_test.go`).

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
- Forgetting to end a span on the error path (use `defer`), so the
  trace shows a hole exactly where the failure was.

## How to run

Run the demo from the Go folder; it walks through this pattern step by step,
including an edge case and an error path, and prints the result of each step.

```bash
cd designpatterns/go
go run ./microservices/distributedtracing/demo
```

Go cannot put a runnable `main` in a library package, so the demo lives in
`demo/main.go` next to the lesson, as its own `package main` that imports the
lesson package.
