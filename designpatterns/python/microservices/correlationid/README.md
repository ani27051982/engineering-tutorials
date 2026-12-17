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

`CorrelationMiddleware(service, id_generator, clock, sink, log_format)` wraps a
handler `handler(request, context)`. For every request it:

1. reads `X-Correlation-ID` (header names are case-insensitive); a valid id
   (1 to 64 characters from `[A-Za-z0-9._-]`) is kept unchanged;
2. otherwise calls `id_generator()`; when a header was present but invalid it
   also logs `WARN invalid correlation id replaced` (without the bad value);
3. hands the handler a `RequestContext` whose `log()` adds `correlation_id` to
   every line and whose `call()` / `outgoing()` add the header to every
   downstream request;
4. sets `X-Correlation-ID` on the response, whatever the handler set.

Log lines use the `logaggregation` formats, so an `Aggregator` can parse them
and `LogQuery(fields={"correlation_id": ...})` finds one request's lines.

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

| Member | Meaning |
|---|---|
| `CORRELATION_HEADER` | `"X-Correlation-ID"` |
| `is_valid_correlation_id(value)` | 1 to 64 characters, each in `[A-Za-z0-9._-]` |
| `sequential_ids(prefix)` | Deterministic generator: `prefix1`, `prefix2`, ... |
| `Request(method, path, headers, body)` / `Response(status, headers, body)` | Frozen dataclasses |
| `CorrelationMiddleware(service, id_generator, clock, sink, log_format="kv")` | `wrap(handler) -> Handler`, `resolve_id(request)` |
| `RequestContext` | `correlation_id`, `service`, `log(level, message, fields=None)`, `outgoing(request)`, `call(downstream, request)` |

`log` raises `ValueError` for an unknown level.

## Usage

```python
from microservices.correlationid import (
    CORRELATION_HEADER, CorrelationMiddleware, Request, Response, sequential_ids)

lines = []
sink = lambda service, line: lines.append(f"{service}|{line}")
clock = lambda: 1000

def payments(request, ctx):
    ctx.log("INFO", "payment captured")
    return Response(200, body="paid")

def gateway(request, ctx):
    ctx.log("INFO", "request received")
    return ctx.call(pay, Request("POST", "/payments"))

pay = CorrelationMiddleware("payments", sequential_ids("pay-"), clock, sink).wrap(payments)
gw = CorrelationMiddleware("gateway", sequential_ids("gw-"), clock, sink).wrap(gateway)

response = gw(Request("GET", "/checkout"))
assert response.headers[CORRELATION_HEADER] == "gw-1"
assert lines == [
    "gateway|ts=1000 level=INFO msg=\"request received\" correlation_id=gw-1",
    "payments|ts=1000 level=INFO msg=\"payment captured\" correlation_id=gw-1",
]
```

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

The `main()` at the end of [correlation_id.py](correlation_id.py) is a runnable
demo (one correlation id flows from the gateway through two services and into
every log line); run it from the language folder:

```bash
cd designpatterns/python
python3 -m microservices.correlationid.correlation_id
```
