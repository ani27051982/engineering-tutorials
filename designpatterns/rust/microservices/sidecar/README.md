# Sidecar

**Put cross-cutting concerns in a proxy deployed next to the application, not in it.**
The orders application handler knows only its business. A `Sidecar` receives
every request first and adds what every service needs: a credential from
configuration, a request id, one retry of a failed `GET`, and per-route
metrics. Reconfiguring the sidecar changes those concerns while the very same
application object keeps serving. In Kubernetes the sidecar is a second
container in the pod (Envoy, the Linkerd proxy); here it is an object wrapping
a handler, which keeps the idea and drops the networking.

## How it works

For each request the sidecar, in this order:

1. keeps the caller's `X-Request-Id` (matched case-insensitively) if it is 1 to
   64 characters from `[A-Za-z0-9._-]`, the rule of `../correlationid`, or
   makes a new one (`req-1`, `req-2`, ... by default; the generator can be
   injected);
2. adds `Authorization: Bearer <auth_token>` when a token is configured,
   replacing any `Authorization` the caller sent, because the platform owns
   that credential;
3. calls the app, and calls it **once more** if the method is `GET`, retries
   are on and the first answer was a failure (status >= 500; Rust handlers
   return a `Response`, so there is no crash to catch). There is no pause
   between the two tries;
4. stamps the request id on the response, counts the request (once, however
   many attempts) and its final 5xx under `"<METHOD> <path>"`, and logs
   `req-1 GET /orders -> 200 attempts=1`. Spaces, control
   characters and Unicode line separators in the method and the path are logged
   as `%XX`.

`reconfigure` swaps the whole configuration for later requests. The behaviour
is pinned by `designpatterns/fixtures/regression/sidecar.json`.

## When to use it

- Many services, possibly in different languages, need the same plumbing
  (mTLS or tokens, tracing ids, retries, metrics) and you want it identical
  and upgradable without rebuilding every service.
- The platform team must change a concern (rotate a credential, turn retries
  off during an incident) without a release of the application.
- Legacy code you cannot change still has to join the service mesh.

## Trade-offs

- Pro: the app stays small and testable; concerns are upgraded in one place.
- Pro: one implementation for every language in the fleet.
- Con: one more hop and one more process per instance (latency, memory).
- Con: the concerns are invisible from the app's code; debugging needs the
  sidecar's log and metrics, which is why this one keeps both.
- Con: a retry in the sidecar and another in the client multiply load; keep
  exactly one layer responsible for retries.
- Con: this one keeps a counter for every path it ever saw, so `/orders/1`,
  `/orders/2`, ... (or a caller who makes paths up) use more and more memory. A
  real proxy counts per route template (`/orders/{id}`) and ships its log away.

## Public API

Module `designpatterns::microservices::sidecar`, built on the API gateway's
`Request` and `Response`. Header names are lowercase, as everywhere in the
Rust crate.

| Item | Meaning |
|---|---|
| `SidecarConfig::new(auth_token, retry_idempotent)` | A plain value; `""` = no token; `Default` is `("", true)` |
| `Sidecar::new(app, config)` | Wraps the closure `app`; missing ids become `req-1`, `req-2`, ... |
| `Sidecar::with_id_generator(app, config, next_id)` | Same, with your own id generator |
| `handle(&mut self, &Request) -> Response` | Always answers; never panics on its own |
| `reconfigure(config)` / `config()` | Swap / read the configuration |
| `metrics() -> Vec<RouteMetrics>` | `RouteMetrics { route, count, errors }`, sorted by route |
| `log() -> &[String]` | One line per request |
| `AUTHORIZATION_HEADER` | `"authorization"` |

## Usage

```rust
use designpatterns::microservices::apigateway::{Request, Response};
use designpatterns::microservices::sidecar::{Sidecar, SidecarConfig};

let app = |r: &Request| {
    Response::new(200, &format!("orders for {}", r.header("authorization").unwrap_or("")))
};
let mut sidecar = Sidecar::new(app, SidecarConfig::new("s3cret", true));
let res = sidecar.handle(&Request::new("GET", "/orders"));
assert_eq!(res.body, "orders for Bearer s3cret");
assert_eq!(res.header("x-request-id"), Some("req-1"));

sidecar.reconfigure(SidecarConfig::new("rotated", false)); // same app, new token, no retries
sidecar.handle(&Request::new("GET", "/orders"));
let m = &sidecar.metrics()[0];
assert_eq!((m.route.as_str(), m.count, m.errors), ("GET /orders", 2, 0));
```

## Common mistakes

- Retrying non-idempotent methods: a `POST` that failed after the app acted
  would create a second order. Only `GET` is retried here.
- Counting attempts instead of requests in the metrics, which inflates both
  traffic and error rate whenever the retry kicks in.
- Letting the caller's `Authorization` header win over the platform's.
- Logging the caller's id or path as it came: a newline in it adds a line to
  the log for a request that never happened.
- Matching `X-Request-Id` case-sensitively, so `x-request-id` from a client is
  ignored and the request ends up with two ids.
- Counting each attempt instead of each request, which doubles the traffic
  and the error rate of every retried route.

## How to run

Run this lesson's demo, which builds the pattern on a small example and
prints each step, from the Rust folder:

```bash
cd designpatterns/rust
cargo run --example microservices_sidecar
```

Rust can't put `main` in a library file, so the demo is
[`demo.rs`](demo.rs) next to the lesson, registered as an `[[example]]`
in `Cargo.toml`.
