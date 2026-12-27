# API Gateway (R)

**What it is.** A single entry point in front of many services. It routes each request
to a backend by path prefix and adds cross-cutting concerns in one place: here an
`x-request-id` header (a client's own id is kept, so one id follows the request through
every service) and mapping backend failures to HTTP status codes.

**When to use it.** Clients should not know the service topology; you want one place for
auth, rate limits, request ids, TLS and error mapping.

## Routing rule (matches `fixtures/regression/apigateway.json`)

* A prefix matches when `path == prefix` or `path` starts with `prefix + "/"`, so
  `/users` matches `/users/42` but **not** `/usersx`.
* `/` is a catch-all.
* The longest matching prefix wins; nothing matches → `"404"`.

## Trade-offs

| Pros | Cons |
|---|---|
| Clients see one stable API | A single point of failure and a possible bottleneck |
| Cross-cutting concerns implemented once | Risk of business logic creeping into the gateway |
| Backends can move or split freely | Extra network hop in a real deployment |

Error mapping: unknown path → 404; no handler registered → 502; a handler error → its
`status` field if it has one (a circuit breaker's 503), otherwise 502.

**R note.** R's standard library has no HTTP server, so unlike Java, Python, Node.js and
Go there is no localhost HTTP test. "Services" are R functions `function(request) ->
http_response()`, which keeps everything in-process and deterministic.

## API

| Name | Purpose |
|---|---|
| `match_route(routes, path)` | Pure routing over a list of `c(prefix, service)` |
| `prefix_matches(prefix, path)` | Segment-boundary test |
| `http_response(status, body, headers)` | Response list |
| `ApiGateway$new(request_id_generator)` | Gateway; ids default to `req-1`, `req-2`, ... |
| `$add_route(prefix, service)` | Trailing `/` dropped; must start with `/` (`invalid_route_error`) |
| `$register_service(service, handler)`, `$route(path)`, `$handle(request)` | Wiring and dispatch |

## Usage

```r
gw <- ApiGateway$new()
gw$add_route("/users", "user-service")
gw$register_service("user-service", function(req) http_response(200L, "hi"))
gw$handle(list(method = "GET", path = "/users/7"))$status   # 200
```

## Common mistakes

* `startsWith(path, prefix)` alone: `/users` would capture `/usersx`.
* Picking the first match instead of the longest.
* Letting one crashing backend crash the gateway instead of answering 502.
* Returning backend error messages to clients. The answer names only the
  service; the detail belongs in the logs.

## How to run

`apigateway.R` ends with a demo that exercises this lesson and prints each step; it sits
in an `if (sys.nframe() == 0L)` block, so it runs only when the file is executed as a
script, never when `load_all.R` or the tests source it:

```bash
cd designpatterns/r
Rscript microservices/apigateway/apigateway.R
```
