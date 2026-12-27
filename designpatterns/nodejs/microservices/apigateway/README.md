# API Gateway (Node.js)

**What it is.** A single entry point that routes each request to the right
backend service and applies cross-cutting concerns. Here: `ApiGateway` with a
`RouteTable`, a request-id header and `createHttpServer()` for real HTTP.

**When to use it.** Many services behind one public URL; clients should not
know the service layout; you want one place for ids, auth, rate limits.

## Routing (matches `fixtures/regression/apigateway.json`)

The longest prefix that matches on a **path-segment boundary** wins:
`/users` matches `/users` and `/users/42`, not `/usersx`. `/` is a catch-all.
No match → 404. The query string is ignored for routing.

## Responses

| Situation | Status |
|---|---|
| no route | 404 |
| route, no registered handler | 502 |
| handler throws with `statusCode` (or `cause.statusCode`) 4xx/5xx | that code (an open circuit → 503) |
| handler throws anything else | 502 |

Every forwarded request and response carries `x-request-id`; an incoming id
is kept so one request can be traced across services. Ids come from an
injected generator (`req-1`, `req-2`, ... by default) so tests are
deterministic.

## Trade-offs

- **Pro:** clients see one API; concerns live in one place.
- **Con:** a single point of failure and a possible bottleneck; keep business
  logic out of it.

## API

| Member | Description |
|---|---|
| `new ApiGateway({ idGenerator })` | |
| `route(prefix, service)` | chainable; bad or duplicate prefix → error |
| `register(service, handler)` | handler `(request) => response` (may be async) |
| `handle({ method, path, headers, body })` | `Promise<{ status, headers, body }>` |
| `createHttpServer(gateway)` | a `node:http` server; `listen(0, '127.0.0.1')` in tests |
| `RouteTable`, `prefixMatches`, `statusFor` | building blocks, exported for tests |

## Usage

```js
const gateway = new ApiGateway()
  .route('/users', 'user-service')
  .register('user-service', (req) => ({ status: 200, body: `user ${req.path}` }));
await gateway.handle({ path: '/users/42' }); // { status: 200, headers: { 'x-request-id': 'req-1' }, ... }
```

## Common mistakes

- `path.startsWith(prefix)` without the segment check.
- Picking the first matching route instead of the longest.
- Turning every backend failure into 500 instead of 502/503.
- Returning backend error messages to clients. The answer names only the
  service; the detail belongs in the logs.

## How to run

`api-gateway.js` ends with a `main()` that demonstrates the pattern step by step;
run the file directly from the language folder (importing it does not run the
demo):

```bash
cd designpatterns/nodejs
node microservices/apigateway/api-gateway.js
```
