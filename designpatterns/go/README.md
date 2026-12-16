# Design patterns in Go

Seventeen patterns (four creational, four structural, four behavioral, five
microservices) as small, tested Go packages. Every folder has the same name in
all six languages of this repo (see `../../CONTRIBUTING.md`), so you can read
the Go version next to the Python or Rust one.

## Layout

```
designpatterns/go/
├── go.mod                      module tutorials/designpatterns (go 1.22, no dependencies)
├── Makefile                    test-unit, test-integration, test-regression, test (+ vet, fmt, race)
├── creational/
│   ├── singleton/              singleton.go  singleton_test.go  README.md
│   ├── factorymethod/
│   ├── builder/
│   └── prototype/
├── structural/
│   ├── adapter/  decorator/  facade/  proxy/
├── behavioral/
│   ├── strategy/  observer/  command/  state/
├── microservices/
│   ├── apigateway/  circuitbreaker/  retry/  saga/  outbox/
└── tests/
    ├── integration/            //go:build integration  (patterns used together)
    └── regression/             //go:build regression   (shared JSON fixtures + named bugs)
```

Each pattern folder is one package (`<pattern>.go`), its unit tests
(`<pattern>_test.go`) and a `README.md` with the concept, trade-offs, API,
a usage snippet and common mistakes.

## Prerequisites

* Go 1.22 or newer (`go version`). No third-party modules: everything uses the
  standard library, so there is nothing to download.
* `make` (or copy the commands from the Makefile).

## Running the tests

```sh
make test-unit          # go test ./creational/... ./structural/... ./behavioral/... ./microservices/...
make test-integration   # go test -tags integration ./tests/integration/...
make test-regression    # go test -tags regression ./tests/regression/...
make test               # all three
make vet                # go vet with and without the build tags
make fmt                # fails if any file is not gofmt-formatted
make race               # every suite under the race detector (needs cgo)
```

Run one pattern: `go test ./behavioral/state/ -v`. Run one test:
`go test ./behavioral/state/ -run TestMementoRestore -v`.

## Go-specific notes

* **Unit tests sit next to the code.** That is the Go convention: `go test`
  compiles `foo_test.go` with the package it tests, and there is no separate
  test tree to keep in sync. The tests use the external `package foo_test`
  form, so they exercise only the exported API, as a user would.
* **Integration and regression tests use build tags.** They live under
  `tests/` (as in the other languages) and start with `//go:build integration`
  or `//go:build regression`, so a plain `go test ./...` skips them. Each of
  those folders also has an untagged `doc.go`, which keeps the package valid
  when no tag is set: without it, `go vet ./...` would fail with "build
  constraints exclude all Go files".
* **Fixtures** are read from `../fixtures/regression/<name>.json` relative to
  this folder. The test helper walks up from the package directory to
  `go.mod` to find that folder, so tests work from any working directory.
* **`-count=1`** in the Makefile disables Go's test cache, which would not
  notice a changed fixture file outside the module.
* **Errors are values.** Functions return `(T, error)`; failures are sentinel
  errors (`ErrOpen`, `ErrUnknownChannel`, ...) wrapped with `%w`, so callers
  test them with `errors.Is`. The one documented panic is `saga.Add` with a
  nil action, a programming error.
* **Time is injected.** Breaker, proxy and retry take a clock
  (`func() time.Time`) or a sleeper (`func(time.Duration)`), so tests are
  deterministic and never sleep.
* **Concurrency.** Types that are naturally shared (singleton, proxy, event
  bus, circuit breaker, gateway, outbox store) are safe for concurrent use and
  pass `make race`. Others (editor history, state machine, facade subsystems)
  document that they are not.

## Topics

| Group | Pattern | One-line idea |
|---|---|---|
| creational | [singleton](creational/singleton/README.md) | one lazily created, thread-safe `AppConfig` |
| creational | [factorymethod](creational/factorymethod/README.md) | `Factory.Create("email" / "sms" / "push")` returns a `Notifier` |
| creational | [builder](creational/builder/README.md) | fluent `HTTPRequest` builder validated by `Build()` |
| creational | [prototype](creational/prototype/README.md) | deep `Clone()` and a prototype registry |
| structural | [adapter](structural/adapter/README.md) | legacy Fahrenheit sensor behind a Celsius interface |
| structural | [decorator](structural/decorator/README.md) | coffee + add-ons, each wrapping the last |
| structural | [facade](structural/facade/README.md) | `PlaceOrder` over inventory, payment, shipping |
| structural | [proxy](structural/proxy/README.md) | caching and protection proxies over a slow service |
| behavioral | [strategy](behavioral/strategy/README.md) | regular / percentage / bulk pricing |
| behavioral | [observer](behavioral/observer/README.md) | in-process `EventBus` with ordered delivery |
| behavioral | [command](behavioral/command/README.md) | text editor commands with undo/redo |
| behavioral | [state](behavioral/state/README.md) | order lifecycle, one type per state |
| microservices | [apigateway](microservices/apigateway/README.md) | longest-prefix routing, request ids, real HTTP |
| microservices | [circuitbreaker](microservices/circuitbreaker/README.md) | CLOSED / OPEN / HALF_OPEN with an injected clock |
| microservices | [retry](microservices/retry/README.md) | capped exponential backoff, injected sleeper, jitter hook |
| microservices | [saga](microservices/saga/README.md) | orchestrated steps with reverse-order compensation |
| microservices | [outbox](microservices/outbox/README.md) | atomic save + event, relay, idempotent consumer |

## What the integration tests cover

| File | Patterns |
|---|---|
| `gateway_resilience_test.go` | gateway -> retry -> circuit breaker -> flaky backend (503 while open, 200 after reset) |
| `saga_facade_test.go` | saga steps on the facade's subsystems; failed payment restores stock |
| `outbox_observer_test.go` | outbox relay -> event bus -> idempotent consumer, with a lost ack and repeated relay runs |
| `command_state_test.go` | commands (with mementos) driving the order state machine, undo/redo |
| `checkout_flow_test.go` | decorator + strategy + builder + factory method in one checkout |
| `gateway_http_test.go` | the gateway over real localhost HTTP (`net/http/httptest`) |

The regression suite replays all nine files in `../fixtures/regression/` and
adds named tests for easy-to-reintroduce bugs (retry delay overflow, sleeping
after the last attempt, `/usersx` routed to `/users`, a failed half-open trial
not restarting the timeout, shallow prototype clones, a deadlocking event bus,
an outbox relay that reorders events).
