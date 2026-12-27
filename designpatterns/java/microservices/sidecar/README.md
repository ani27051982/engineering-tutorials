# Sidecar

**Put cross-cutting concerns in a proxy deployed next to the application, not in it.**
The orders application handler knows only its business. A `Sidecar` receives
every request first and adds what every service needs: a credential from
configuration, a request id, one retry of a failed `GET`, and per-route
metrics. Reconfiguring the sidecar changes those concerns while the very same
application object keeps serving. In Kubernetes the sidecar is a second
container in the pod (Envoy, the Linkerd proxy); here it is an object wrapping
a handler, which keeps the idea and drops the networking.

## How to run

`Sidecar.java` has a `main` that runs this lesson on a small example and prints one line per step: the app contains business logic only; the sidecar next to it adds the request id, injects the platform's auth token (replacing whatever the caller sent), retries a failed GET once (never a POST), and keeps per-route metrics and a log. The config is swapped at run time without touching the app; a null token is rejected.
Run it from the language folder:

```bash
cd designpatterns/java
make run CLASS=microservices.sidecar.Sidecar
# or without make:
mvn -q compile && java -cp target/classes microservices.sidecar.Sidecar
```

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
   are on and the first answer was a failure (status >= 500 or a crash, which
   becomes `502 app error: ...`). There is no pause between the two tries;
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

Package `microservices.sidecar`, built on the request and response records of
`microservices.apigateway`.

| Type / member | Meaning |
|---|---|
| `record SidecarConfig(String authToken, boolean retryIdempotent)` | `""` = no token |
| `Sidecar(ServiceHandler app, SidecarConfig config[, Supplier<String> requestIds])` | Wraps the app; is itself a `ServiceHandler` |
| `GatewayResponse handle(GatewayRequest)` | Never throws; a `RuntimeException` from the app becomes `502` |
| `void reconfigure(SidecarConfig)` / `SidecarConfig config()` | Swap / read the configuration |
| `List<RouteMetrics> metrics()` | `record RouteMetrics(String route, int count, int errors)`, sorted by route |
| `List<String> log()` | One line per request (an immutable copy) |
| `Sidecar.AUTHORIZATION_HEADER` | `"Authorization"` |

## Usage

```java
ServiceHandler ordersApp = request ->                       // business logic only
        GatewayResponse.of(200, "orders for " + request.headers().get("Authorization"));

Sidecar sidecar = new Sidecar(ordersApp, new SidecarConfig("s3cret", true));
GatewayResponse response = sidecar.handle(GatewayRequest.get("/orders"));
// response.body() == "orders for Bearer s3cret", X-Request-Id == "req-1"

sidecar.reconfigure(new SidecarConfig("rotated", false));    // same app, new token
sidecar.handle(GatewayRequest.get("/orders"));
// sidecar.metrics() == [RouteMetrics[route=GET /orders, count=2, errors=0]]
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
- Letting a crash in the app escape the proxy: the sidecar must always answer.
