# API Gateway

**A single entry point that routes each request to the right back-end service.**
Clients talk to one host; the gateway picks the service by path prefix, adds
cross-cutting concerns (here a request id) and translates failures into HTTP
status codes.

Routing matches `fixtures/regression/apigateway.json`.

## Routing rule

The **longest prefix that matches on a path-segment boundary** wins:

| Path | Routes `/users`, `/users/admin`, `/` | Without `/` |
|---|---|---|
| `/users/42` | `/users` | `/users` |
| `/users/admin/audit` | `/users/admin` | `/users/admin` |
| `/usersx` | `/` (catch-all) | no route -> 404 |

`/users` matches `/users` and `/users/...`, never `/usersx`.

## Gateway behaviour

- Adds `X-Request-Id` (`req-1`, `req-2`, ... by default, injectable) to the
  forwarded request and to the response; an id sent by the client is kept.
- No route -> **404**. Route without a registered handler -> **502**.
- Handler raised -> the exception's `http_status` attribute if it has one
  (`CircuitOpenError` -> **503**), otherwise **502**. Duck typing keeps the
  gateway free of imports from the resilience modules.
- `GatewayServer` serves the gateway over real HTTP with the standard
  library's `ThreadingHTTPServer` (for tests and demos, not production).

## When to use

- Many services, many clients: one place for routing, authentication, rate
  limiting, request ids, TLS.

## Trade-offs

- Pro: clients need one address; cross-cutting concerns live in one place.
- Con: an extra network hop and a single point of failure (run several).
- Con: risk of putting business logic in the gateway. Keep it to routing and
  cross-cutting concerns.

## API

| Member | Meaning |
|---|---|
| `Router(routes)` | `add_route(prefix, service)` (must start with `/`), `resolve(path) -> service or None` |
| `ApiGateway(router, request_ids=None)` | `register_service(name, handler)`, `handle(Request) -> Response` (never raises) |
| `Request(method, path, headers, body)` / `Response(status, body, headers)` | Frozen dataclasses |
| `GatewayServer(gateway, host, port=0)` | Context manager; `base_url`, `port` |

## Usage

```python
from microservices.apigateway import ApiGateway, Request, Response, Router

gateway = ApiGateway(Router([("/users", "users"), ("/", "web")]))
gateway.register_service("users", lambda req: Response(200, f"user page {req.path}"))
gateway.register_service("web", lambda req: Response(200, "home"))
assert gateway.handle(Request("GET", "/users/7")).body == "user page /users/7"
assert gateway.handle(Request("GET", "/usersx")).body == "home"
```

## Common mistakes

- `path.startswith(prefix)` without the segment check (`/usersx` -> users).
- Picking the first matching route instead of the longest.
- Letting a handler exception escape: the client then sees a dropped
  connection instead of a 502/503.
- Sending localhost test traffic through an `HTTP_PROXY` (the HTTP test builds
  an opener with an empty `ProxyHandler`).
- Returning backend error messages to clients. The answer names only the
  service; the detail belongs in the logs.

## How to run

The `main()` at the end of [gateway.py](gateway.py) is a runnable demo (route
requests by longest prefix, keep the request id, and turn failures into status
codes); run it from the language folder:

```bash
cd designpatterns/python
python3 -m microservices.apigateway.gateway
```
