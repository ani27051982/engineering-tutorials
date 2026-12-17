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

`CorrelationMiddleware$new(service, id_generator, clock, sink, log_format)` wraps a
handler `function(request, context)`. For every request it:

1. reads `X-Correlation-ID` (header names are case-insensitive); a valid id
   (1 to 64 characters from `[A-Za-z0-9._-]`) is kept unchanged;
2. otherwise calls the id generator; when a header was present but invalid it
   also logs `WARN invalid correlation id replaced` (without the bad value);
3. hands the handler a `RequestContext` whose `log()` adds `correlation_id` to
   every line and whose `call()` / `outgoing()` add the header to every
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

File `microservices/correlationid/correlationid.R` (loaded by `load_all.R`).

```r
CORRELATION_HEADER                      # "X-Correlation-ID"
is_valid_correlation_id(value)          # 1 to 64 of [A-Za-z0-9._-]
sequential_ids(prefix)                  # function() -> prefix1, prefix2, ...

service_request(method, path, headers = list(), body = "")
service_response(status, body = "", headers = list())
header_value(headers, name)             # case-insensitive; NULL when absent
with_header(headers, name, value)       # replaces any differently-cased copy

mw <- CorrelationMiddleware$new(service, id_generator, clock, sink, log_format = "kv")  # or "json"
handler <- mw$wrap(function(request, context) service_response(200L))  # function(request)
mw$resolve_id(request)                  # list(id, replaced)

context$correlation_id; context$service
context$log(level, message, fields = list())   # unknown_level_error
context$outgoing(request)
context$call(downstream, request)
```

## Usage

```r
source("load_all.R")
lines <- character()
sink <- function(service, line) lines <<- c(lines, paste0(service, "|", line))
clock <- function() 1000

pay <- CorrelationMiddleware$new("payments", sequential_ids("pay-"), clock, sink)$wrap(
  function(request, context) {
    context$log("INFO", "payment captured")
    service_response(200L, "paid")
  })
gw <- CorrelationMiddleware$new("gateway", sequential_ids("gw-"), clock, sink)$wrap(
  function(request, context) {
    context$log("INFO", "request received")
    context$call(pay, service_request("POST", "/payments"))
  })

response <- gw(service_request("GET", "/checkout"))
header_value(response$headers, CORRELATION_HEADER)  # "gw-1"
lines
#> [1] "gateway|ts=1000 level=INFO msg=\"request received\" correlation_id=gw-1"
#> [2] "payments|ts=1000 level=INFO msg=\"payment captured\" correlation_id=gw-1"
```

Production R services (e.g. plumber APIs) usually keep the id in a
request-scoped object; this lesson passes `context` explicitly so the flow is
visible.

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

`correlationid.R` ends with a demo that exercises this lesson and prints each step; it
sits in an `if (sys.nframe() == 0L)` block, so it runs only when the file is executed as
a script, never when `load_all.R` or the tests source it:

```bash
cd designpatterns/r
Rscript microservices/correlationid/correlationid.R
```
