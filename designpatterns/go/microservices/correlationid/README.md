# Correlation ID

**One id that ties together everything a single request caused, in every
service.** The edge service reads the id from the `X-Correlation-ID` header or
makes one; every service puts it into each log line and forwards it on each
downstream call, and the response echoes it so the client can quote it in a
support ticket.

Behaviour matches `fixtures/regression/correlationid.json`; the exact rules
are in `designpatterns/contracts/microservices_observability.md`.

## How it works

```text
client ──(no header)──> gateway ──X-Correlation-ID: gw-1──> orders ──X-Correlation-ID: gw-1──> payments
                          │                                   │                                   │
   {"ts":1000,"level":"INFO","msg":"request received","correlation_id":"gw-1",...}
                     ts=1000 level=INFO msg="creating order" correlation_id=gw-1 order_id=42
                                                ts=1000 level=INFO msg="payment captured" amount_cents=1999 correlation_id=gw-1
<──── X-Correlation-ID: gw-1 ─────
```

`NewCorrelationMiddleware(service, idGenerator, clock, sink, logFormat)` wraps a
handler `func(req Request, ctx *RequestContext) Response`. For every request it:

1. reads `X-Correlation-ID` (header names are case-insensitive); a valid id
   (1 to 64 characters from `[A-Za-z0-9._-]`) is kept unchanged;
2. otherwise calls the id generator; when a header was present but invalid it
   also logs `WARN invalid correlation id replaced` (without the bad value);
3. hands the handler a `RequestContext` whose `Log()` adds `correlation_id` to
   every line and whose `Call()` / `Outgoing()` add the header to every
   downstream request;
4. sets `X-Correlation-ID` on the response, whatever the handler set.

Log lines use the `logaggregation` formats, so an `Aggregator` can parse them
and a query on the field `correlation_id` finds one request's lines.

## When to use

- Any system with more than one service: without an id, matching the lines of
  one failed request across services is guesswork based on timestamps.
- Asynchronous work (queues, jobs): put the id in the message too.

## Trade-offs

- Pro: cheap (one header, one field) and works with plain logs, no tracing
  back end needed.
- Pro: clients and support staff can quote one id.
- Con: only an id, no timing or parent/child structure. Use distributed tracing
  for that (many systems log the trace id as the correlation id).
- Con: every service and every client library must forward it; one hop that
  forgets breaks the chain.
- Con: the id comes from outside, so it must be validated before it reaches
  headers and logs.

## API

Package `tutorials/designpatterns/microservices/correlationid`.

```go
const CorrelationHeader = "X-Correlation-ID"
func IsValidCorrelationID(value string) bool       // 1 to 64 of [A-Za-z0-9._-]
func SequentialIDs(prefix string) func() string    // prefix1, prefix2, ...

type Request struct{ Method, Path string; Headers map[string]string; Body string }  // Header(name) is case-insensitive
type Response struct{ Status int; Headers map[string]string; Body string }
type Handler func(Request) Response
type ContextHandler func(Request, *RequestContext) Response

func NewCorrelationMiddleware(service string, idGenerator func() string, clock func() int64,
    sink func(service, line string), format LogFormat) *CorrelationMiddleware // LogKV (also "") or LogJSON
func (m *CorrelationMiddleware) Wrap(handler ContextHandler) Handler
func (m *CorrelationMiddleware) ResolveID(request Request) (id string, replaced bool)

func (c *RequestContext) CorrelationID() string
func (c *RequestContext) Log(level, message string, fields map[string]string) error // ErrUnknownLevel
func (c *RequestContext) Outgoing(request Request) Request
func (c *RequestContext) Call(downstream Handler, request Request) Response
```

## Usage

```go
var lines []string
sink := func(service, line string) { lines = append(lines, service+"|"+line) }
clock := func() int64 { return 1000 }

pay := correlationid.NewCorrelationMiddleware("payments", correlationid.SequentialIDs("pay-"), clock, sink, correlationid.LogKV).
    Wrap(func(req correlationid.Request, ctx *correlationid.RequestContext) correlationid.Response {
        ctx.Log("INFO", "payment captured", nil)
        return correlationid.Response{Status: 200, Body: "paid"}
    })
gw := correlationid.NewCorrelationMiddleware("gateway", correlationid.SequentialIDs("gw-"), clock, sink, correlationid.LogKV).
    Wrap(func(req correlationid.Request, ctx *correlationid.RequestContext) correlationid.Response {
        ctx.Log("INFO", "request received", nil)
        return ctx.Call(pay, correlationid.Request{Method: "POST", Path: "/payments"})
    })

resp := gw(correlationid.Request{Method: "GET", Path: "/checkout"})
id, _ := resp.Header(correlationid.CorrelationHeader) // "gw-1"
// lines: gateway|ts=1000 level=INFO msg="request received" correlation_id=gw-1
//        payments|ts=1000 level=INFO msg="payment captured" correlation_id=gw-1
```

Production Go code usually carries the id in a `context.Context`; this
lesson passes `*RequestContext` explicitly so the flow is visible.

## Common mistakes

- Generating a new id in every service instead of reusing the incoming one.
- Trusting the incoming header: a value with CR/LF forges headers or log lines.
  Validate it and replace it, and never log the rejected value.
- Logging the id in some lines only; a query by id then misses exactly the
  line you need.
- Forgetting to forward it on one hop (a retry wrapper, a queue, a thread
  pool), or forwarding two differently-cased copies of the header.
- Not echoing it in the response, so the client cannot report it.

## How to run

Run the demo from the Go folder; it walks through this pattern step by step,
including an edge case and an error path, and prints the result of each step.

```bash
cd designpatterns/go
go run ./microservices/correlationid/demo
```

Go cannot put a runnable `main` in a library package, so the demo lives in
`demo/main.go` next to the lesson, as its own `package main` that imports the
lesson package.
