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

File `microservices/distributedtracing/distributedtracing.R` (loaded by `load_all.R`).

```r
TRACEPARENT_HEADER                      # "traceparent"
SPAN_STATUSES                           # c("UNSET", "OK", "ERROR")
span_context(trace_id, span_id, sampled = TRUE)
SequentialIdGenerator$new()             # $next_trace_id(), $next_span_id(): 1, 2, ... in hex

tracer <- Tracer$new(service, clock, ids, collector)   # clock: function() -> ms
span <- tracer$start_span(name, parent = NULL)         # parent: a span_context; NULL = new trace
span <- tracer$start_span_from_headers(name, headers)  # headers: named list

span$set_attribute(key, value)          # span_ended_error once ended
span$set_status("OK")                   # also unknown_status_error
span$end()                              # returns a span_data; span_ended_error on a second call
span$context(); span$trace_id(); span$span_id(); span$parent_id()  # NA for a root

span_data(trace_id, span_id, parent_id, name, service, start_ms, end_ms, status, attributes)
span_duration_ms(span_data)
SpanCollector$new()                     # $export(), $spans(), $trace(trace_id), $trace_ids()

format_traceparent(context)
parse_traceparent(text)                 # span_context or NULL
inject(context, headers = list())       # returns the new headers
extract(headers)                        # span_context or NULL

tree <- build_trace(spans)              # trace_error for bad input
tree$roots()                            # nodes: list(span, children, duration_ms)
tree$render()                           # character vector
tree$critical_path()                    # list of nodes
```

## Usage

```r
source("load_all.R")
clock_env <- new.env(); clock_env$now <- 0
clock <- function() clock_env$now
collector <- SpanCollector$new()
ids <- SequentialIdGenerator$new()
gateway <- Tracer$new("gateway", clock, ids, collector)
orders <- Tracer$new("orders", clock, ids, collector)

root <- gateway$start_span("GET /checkout")
headers <- inject(root$context())          # sent with the HTTP call
child <- orders$start_span_from_headers("POST /orders", headers)
clock_env$now <- 30
child$end()
clock_env$now <- 32
root$end()

build_trace(collector$trace(root$trace_id()))$render()
#> [1] "gateway:GET /checkout 32ms" "  orders:POST /orders 30ms"
```

`on.exit(span$end())` right after starting a span is the simplest way to make
sure the error paths end it too (see `tests/integration/test-observability-stack.R`).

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
- Forgetting to end a span on the error path (use `on.exit()` or `tryCatch(finally = )`), so the
  trace shows a hole exactly where the failure was.

## How to run

`distributedtracing.R` ends with a demo that exercises this lesson and prints each step;
it sits in an `if (sys.nframe() == 0L)` block, so it runs only when the file is executed
as a script, never when `load_all.R` or the tests source it:

```bash
cd designpatterns/r
Rscript microservices/distributedtracing/distributedtracing.R
```
