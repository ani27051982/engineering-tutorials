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

`CorrelationMiddleware::new(service, id_generator, clock, sink, log_format)` wraps a
handler `Fn(&Request, &RequestContext) -> Response`. For every request it:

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

Module `designpatterns::microservices::correlationid`.

```rust
pub const CORRELATION_HEADER: &str = "X-Correlation-ID";
pub fn is_valid_correlation_id(value: &str) -> bool;  // 1 to 64 of [A-Za-z0-9._-]
pub fn sequential_ids(prefix: &str) -> IdGenerator;  // prefix1, prefix2, ...

pub type IdGenerator = Rc<dyn Fn() -> String>;
pub type Clock = Rc<dyn Fn() -> u64>;
pub type Sink = Rc<dyn Fn(&str, &str)>;               // (service, line)
pub type Handler = Rc<dyn Fn(&Request) -> Response>;

pub struct Request { pub method, pub path, pub headers: BTreeMap<String, String>, pub body }
impl Request { new(method, path), with_header(name, value), header(name) }  // header() ignores case
pub struct Response { pub status: u16, pub headers, pub body }  // Response::new(status, body), header(name)

impl CorrelationMiddleware {
    pub fn new(service: &str, id_generator: IdGenerator, clock: Clock, sink: Sink, format: LogFormat) -> Self; // Kv | Json
    pub fn wrap(&self, handler: impl Fn(&Request, &RequestContext) -> Response + 'static) -> Handler;
    pub fn resolve_id(&self, request: &Request) -> (String, bool);  // (id, replaced)
}
impl RequestContext {
    pub fn correlation_id(&self) -> &str;
    pub fn log(&self, level: &str, message: &str, fields: &BTreeMap<String, String>) -> Result<(), UnknownLevel>;
    pub fn outgoing(&self, request: &Request) -> Request;
    pub fn call(&self, downstream: &Handler, request: &Request) -> Response;
}
```

## Usage

```rust
use std::cell::RefCell;
use std::collections::BTreeMap;
use std::rc::Rc;
use designpatterns::microservices::correlationid::*;

let lines = Rc::new(RefCell::new(Vec::new()));
let sink: Sink = { let lines = lines.clone(); Rc::new(move |s: &str, l: &str| lines.borrow_mut().push(format!("{s}|{l}"))) };
let clock: Clock = Rc::new(|| 1000);

let pay = CorrelationMiddleware::new("payments", sequential_ids("pay-"), clock.clone(), sink.clone(), LogFormat::Kv)
    .wrap(|_req, ctx| {
        ctx.log("INFO", "payment captured", &BTreeMap::new()).unwrap();
        Response::new(200, "paid")
    });
let gw = CorrelationMiddleware::new("gateway", sequential_ids("gw-"), clock, sink, LogFormat::Kv)
    .wrap(move |_req, ctx| {
        ctx.log("INFO", "request received", &BTreeMap::new()).unwrap();
        ctx.call(&pay, &Request::new("POST", "/payments"))
    });

let response = gw(&Request::new("GET", "/checkout"));
assert_eq!(response.header(CORRELATION_HEADER), Some("gw-1"));
// lines: gateway|ts=1000 level=INFO msg="request received" correlation_id=gw-1
//        payments|ts=1000 level=INFO msg="payment captured" correlation_id=gw-1
```

Production Rust services usually keep the id in task-local or request
extension storage; this lesson passes `&RequestContext` explicitly so the
flow is visible.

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

Run this lesson's demo, which builds the pattern on a small example and
prints each step, from the Rust folder:

```bash
cd designpatterns/rust
cargo run --example microservices_correlationid
```

Rust can't put `main` in a library file, so the demo is
[`demo.rs`](demo.rs) next to the lesson, registered as an `[[example]]`
in `Cargo.toml`.
