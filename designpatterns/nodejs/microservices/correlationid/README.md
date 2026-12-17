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

`new CorrelationMiddleware({ service, idGenerator, clock, sink, logFormat })` wraps a
handler `(request, context) => response`. For every request it:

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

Module `microservices/correlationid/correlation-id.js`.

| Export | Meaning |
|---|---|
| `CORRELATION_HEADER` | `'X-Correlation-ID'` |
| `isValidCorrelationId(value)` | 1 to 64 characters, each in `[A-Za-z0-9._-]` |
| `sequentialIds(prefix)` | Deterministic generator: `prefix1`, `prefix2`, ... |
| `Request` / `Response` | Plain objects `{ method, path, headers, body }` / `{ status, headers, body }` |
| `new CorrelationMiddleware({ service, idGenerator, clock, sink, logFormat = 'kv' })` | `wrap(handler)` returns an `async (request) => response` |
| `RequestContext` | `correlationId`, `service`, `log(level, message, fields = {})`, `outgoing(request)`, `call(downstream, request)` (async) |
| `formatLogLine(format, ts, level, message, fields)` | The line layout shared with `logaggregation` |

`log` throws `RangeError` for an unknown level.

## Usage

```js
import { CORRELATION_HEADER, CorrelationMiddleware, sequentialIds } from './microservices/correlationid/correlation-id.js';

const lines = [];
const sink = (service, line) => lines.push(`${service}|${line}`);
const clock = () => 1000;

const pay = new CorrelationMiddleware({ service: 'payments', idGenerator: sequentialIds('pay-'), clock, sink })
  .wrap((request, ctx) => {
    ctx.log('INFO', 'payment captured');
    return { status: 200, body: 'paid' };
  });
const gw = new CorrelationMiddleware({ service: 'gateway', idGenerator: sequentialIds('gw-'), clock, sink })
  .wrap((request, ctx) => {
    ctx.log('INFO', 'request received');
    return ctx.call(pay, { method: 'POST', path: '/payments' });
  });

const response = await gw({ method: 'GET', path: '/checkout' });
response.headers[CORRELATION_HEADER]; // 'gw-1'
// lines: gateway|ts=1000 level=INFO msg="request received" correlation_id=gw-1
//        payments|ts=1000 level=INFO msg="payment captured" correlation_id=gw-1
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

`correlation-id.js` ends with a `main()` that demonstrates the pattern step by step;
run the file directly from the language folder (importing it does not run the
demo):

```bash
cd designpatterns/nodejs
node microservices/correlationid/correlation-id.js
```
