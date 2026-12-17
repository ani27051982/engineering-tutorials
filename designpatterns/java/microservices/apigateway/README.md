# API Gateway

Package `microservices.apigateway` · tests: `tests/unit/microservices/apigateway/`, plus the integration and regression suites.

## How to run

`ApiGateway.java` has a `main` that runs this lesson on a small example and prints one line per step: one entry point routes by longest path prefix to registered service handlers, stamps every request and response with a request id (or keeps the caller's), and turns a missing route, a missing service and a crashing service into 404 / 502 responses. A malformed route is rejected. `HttpGatewayServer` puts the same gateway behind real HTTP; the integration tests use it.
Run it from the language folder:

```bash
cd designpatterns/java
make run CLASS=microservices.apigateway.ApiGateway
# or without make:
mvn -q compile && java -cp target/classes microservices.apigateway.ApiGateway
```

## Concept
One entry point in front of many services. `Router` picks a service by longest prefix match on path-segment boundaries (`"/"` is a catch-all, no match means 404; see `apigateway.json`). `ApiGateway` forwards to the registered handler and adds an `X-Request-Id` header. `HttpGatewayServer` exposes the gateway over real HTTP with the JDK's built-in `com.sun.net.httpserver`.

## When to use it
- Clients should see one host and one API while the back end is split into services.
- Cross-cutting concerns (auth, request ids, rate limits, retries) should be handled once.

## Trade-offs
| Pro | Con |
|---|---|
| Clients do not know the service layout | Extra network hop and a component to operate |
| Cross-cutting concerns in one place | Can become a bottleneck or single point of failure |
| Backends can be moved or split behind stable routes | Risk of business logic creeping into the gateway |

Segment boundaries: `/users` matches `/users` and `/users/42` but not `/usersx`. Statuses produced by the gateway itself: 404 (no route), 502 (route but no handler, or the handler threw; the exception text is not leaked). A client-supplied `X-Request-Id` is kept, otherwise ids come from an injected generator (`req-1`, `req-2`, ...).

## API
| Member | Meaning |
|---|---|
| `Router.addRoute(prefix, service)` | prefix starts with `/`, no trailing `/` except root |
| `Optional<String> Router.resolve(path)` | empty means 404 |
| `ApiGateway(router[, idSupplier])`, `register(service, handler)`, `handle(GatewayRequest)` | |
| `GatewayRequest(method, path, headers, body)`, `GatewayResponse(status, headers, body)` | immutable records |
| `HttpGatewayServer(gateway)`, `port()`, `close()` | binds 127.0.0.1 on an ephemeral port |

## Usage
```java
ApiGateway gateway = new ApiGateway(new Router().addRoute("/users", "user-service"))
        .register("user-service", req -> GatewayResponse.of(200, "users"));
try (HttpGatewayServer server = new HttpGatewayServer(gateway)) {
    // GET http://127.0.0.1:{server.port()}/users/42
}
```

## Common mistakes
- `path.startsWith(prefix)` without the `/` boundary (`/usersx` hits the users service).
- First match instead of longest match (route order then changes behaviour).
- Returning backend exception messages to clients.
