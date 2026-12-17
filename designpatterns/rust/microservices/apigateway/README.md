# API Gateway (Rust)

**Concept.** One entry point in front of many services. The gateway routes
each request by path prefix, stamps it with an `x-request-id` (kept if the
client sent one), forwards it to the service's handler and copies the id onto
the response.

Routing (`fixtures/regression/apigateway.json`):

* a prefix matches when the path equals it or continues with `/` after it
  (`/users` matches `/users/42`, not `/usersx`);
* `/` is a catch-all;
* longest prefix wins, the first-added route wins a tie;
* no match: 404. A matching route without a registered handler: 502.

**When to use.** Clients should see one API while services are split
behind it; cross-cutting concerns (auth, request ids, rate limits, retries)
belong in one place.

## Trade-offs

* Pro: single entry point, central cross-cutting concerns, services can move without client changes.
* Con: an extra hop and a potential bottleneck / single point of failure; it
  can accumulate business logic it should not have.
* In-process here (services are closures). The Java, Python, Node.js and Go
  versions also test over localhost HTTP; Rust's standard library has no HTTP
  server and this crate has no runtime dependencies, so there is no HTTP test.

## API

| Item | Meaning |
|---|---|
| `RouteTable::{new, add(prefix, service), resolve(path) -> Option<&str>}` | routing only |
| `Request::{new(method, path), with_header, header}` / `Response::{new(status, body), header}` | messages |
| `ApiGateway::{new, route, register(service, FnMut(&Request) -> Response), handle, routes}` | the gateway |
| `REQUEST_ID_HEADER` | `"x-request-id"` |

## Usage

```rust
use designpatterns::microservices::apigateway::*;

let mut gw = ApiGateway::new();
gw.route("/users", "user-service");
gw.register("user-service", |req: &Request| Response::new(200, &req.path));
let res = gw.handle(Request::new("GET", "/users/7"));
assert_eq!(res.header("x-request-id"), Some("req-1"));
```

## Common mistakes

* `path.starts_with(prefix)` alone: `/usersx` goes to the users service.
* Picking the first match instead of the longest one.
* Generating a new request id when the client already sent one (breaks tracing).

## How to run

Run this lesson's demo, which builds the pattern on a small example and
prints each step, from the Rust folder:

```bash
cd designpatterns/rust
cargo run --example microservices_apigateway
```

Rust can't put `main` in a library file, so the demo is
[`demo.rs`](demo.rs) next to the lesson, registered as an `[[example]]`
in `Cargo.toml`.
