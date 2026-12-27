# API Gateway (Go)

**What it is.** A single entry point in front of many services. The gateway
picks a service by path prefix, forwards the request, adds cross-cutting
concerns (a request id for tracing) and turns backend failures into HTTP
status codes. Clients learn one address; services stay private.

**When to use it.** Microservice back ends with several clients (web, mobile,
partners) that should not know the internal service layout.

## Routing rules (match `fixtures/regression/apigateway.json`)

* Longest matching prefix wins: `/users/admin` beats `/users`.
* Prefixes match on path-segment boundaries only: `/users` matches `/users`
  and `/users/42`, never `/usersx`.
* `/` is a catch-all. With no match, `Resolve` returns `"404"`.

## Status mapping

| Situation | Status |
|---|---|
| no route | 404 |
| route but no handler registered | 502 |
| handler returned an error (timeout, open breaker...) | 503 |
| otherwise | the handler's status (200 if unset) |

Every response carries `X-Request-Id`; an id sent by the client is kept.

## Trade-offs

* Pro: one place for routing, auth, rate limits, tracing.
* Con: a single point of failure and an extra network hop; keep business
  logic out of it.
* Matching is O(routes); a trie would be O(path length) for large tables.

## API

```go
func NewRouter() *Router
func (r *Router) Add(prefix, service string) error   // ErrInvalidPrefix, ErrEmptyService
func (r *Router) Match(path string) (string, bool)
func (r *Router) Resolve(path string) string         // "404" on a miss
type Handler interface { Handle(Request) (Response, error) }
type HandlerFunc func(Request) (Response, error)
func NewGateway(r *Router, nextID func() string) *Gateway  // nil -> "req-1", "req-2", ...
func (g *Gateway) Register(service string, h Handler)
func (g *Gateway) Handle(req Request) Response
func (g *Gateway) ServeHTTP(w http.ResponseWriter, r *http.Request) // real HTTP
```

## Usage

```go
r := apigateway.NewRouter()
r.Add("/users", "users")
gw := apigateway.NewGateway(r, nil)
gw.Register("users", usersHandler)
http.ListenAndServe(":8080", gw)
```

The integration test `gateway_http_test.go` runs this over real localhost HTTP
with `net/http/httptest`.

## Common mistakes

* `strings.HasPrefix(path, prefix)` without the segment boundary check.
* First match instead of longest match (route order then changes behaviour).
* Generating a new request id at every hop, which breaks tracing.
* Returning backend error messages to clients. The answer names only the
  service; the detail belongs in the logs.

## How to run

Run the demo from the Go folder; it walks through this pattern step by step,
including an edge case and an error path, and prints the result of each step.

```bash
cd designpatterns/go
go run ./microservices/apigateway/demo
```

Go cannot put a runnable `main` in a library package, so the demo lives in
`demo/main.go` next to the lesson, as its own `package main` that imports the
lesson package.
