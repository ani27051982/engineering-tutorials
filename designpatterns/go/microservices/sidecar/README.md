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
2. adds `Authorization: Bearer <AuthToken>` when a token is configured,
   replacing any `Authorization` the caller sent, because the platform owns
   that credential;
3. calls the app, and calls it **once more** if the method is `GET`, retries
   are on and the first answer was a failure (status >= 500 or an error from the app, which
   becomes `502 app error: ...`). There is no pause between the two tries;
4. stamps the request id on the response, counts the request (once, however
   many attempts) and its final 5xx under `"<METHOD> <path>"`, and logs
   `req-1 GET /orders -> 200 attempts=1`. Spaces, control
   characters and Unicode line separators in the method and the path are logged
   as `%XX`.

`Reconfigure` swaps the whole configuration for later requests. The behaviour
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

Package `tutorials/designpatterns/microservices/sidecar`, built on
`apigateway.Request`, `Response` and `Handler`. `*Sidecar` is itself an
`apigateway.Handler`, so it can stand wherever the app stood, and it is safe
for concurrent use.

| Member | Meaning |
|---|---|
| `SidecarConfig{AuthToken, RetryIdempotent}` | A plain value; `""` = no token |
| `New(app, config, nextID) *Sidecar` | Wraps `app`; `nextID` makes missing ids (`nil` = `req-1`, `req-2`, ...) |
| `Handle(req) (Response, error)` | The error is always `nil`; an app error becomes `502` |
| `Reconfigure(config)` / `Config()` | Swap / read the configuration |
| `Metrics() []RouteMetrics` | `RouteMetrics{Route, Count, Errors}`, sorted by route (a copy) |
| `Log() []string` | One line per request (a copy) |
| `AuthorizationHeader` | `"Authorization"` |

## Usage

```go
app := apigateway.HandlerFunc(func(r apigateway.Request) (apigateway.Response, error) {
	return apigateway.Response{Status: 200, Body: "orders for " + r.Headers["Authorization"]}, nil
})
s := sidecar.New(app, sidecar.SidecarConfig{AuthToken: "s3cret", RetryIdempotent: true}, nil)
resp, _ := s.Handle(apigateway.Request{Method: "GET", Path: "/orders"})
// resp.Body == "orders for Bearer s3cret", resp.Headers["X-Request-Id"] == "req-1"

s.Reconfigure(sidecar.SidecarConfig{AuthToken: "rotated"}) // same app, new token, no retries
s.Handle(apigateway.Request{Method: "GET", Path: "/orders"})
// s.Metrics() == []sidecar.RouteMetrics{{Route: "GET /orders", Count: 2, Errors: 0}}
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
- Returning the app's error from the proxy: the sidecar must always answer.

## How to run

Run the demo from the Go folder; it walks through this pattern step by step,
including an edge case and an error path, and prints the result of each step.

```bash
cd designpatterns/go
go run ./microservices/sidecar/demo
```

Go cannot put a runnable `main` in a library package, so the demo lives in
`demo/main.go` next to the lesson, as its own `package main` that imports the
lesson package.
