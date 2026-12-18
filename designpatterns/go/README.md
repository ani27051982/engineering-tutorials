# Design patterns in Go

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/go--designpatterns-go.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/go.yml)

Fifty patterns (five creational, seven structural, eleven behavioral,
twenty-seven microservices) as small, tested Go packages. Every folder has the same name in
all six languages of this repo (see `../../CONTRIBUTING.md`), so you can read
the Go version next to the Python or Rust one.

## Layout

```
designpatterns/go/
├── go.mod                      module tutorials/designpatterns (go 1.22, no dependencies)
├── Makefile                    test-unit, test-integration, test-regression, test (+ vet, fmt, race, run-all)
├── creational/
│   ├── singleton/              singleton.go  singleton_test.go  README.md  demo/main.go
│   ├── factorymethod/
│   ├── abstractfactory/
│   ├── builder/
│   └── prototype/
├── structural/
│   ├── adapter/  decorator/  facade/  proxy/  bridge/  composite/  flyweight/
├── behavioral/
│   ├── strategy/  observer/  command/  state/
│   ├── chainofresponsibility/  iterator/  mediator/  memento/
│   ├── templatemethod/  visitor/  interpreter/
├── microservices/
│   ├── apigateway/  servicediscovery/  apicomposition/  backendforfrontend/  pubsub/
│   ├── circuitbreaker/  retry/  bulkhead/  ratelimiter/  timeout/  fallback/  healthcheck/
│   ├── saga/  outbox/  databaseperservice/  cqrs/  eventsourcing/  idempotentconsumer/  deadletterqueue/
│   ├── sidecar/  stranglerfig/  bluegreen/  canary/  featureflags/
│   ├── distributedtracing/  logaggregation/  correlationid/
└── tests/
    ├── integration/            //go:build integration  (patterns used together)
    └── regression/             //go:build regression   (shared JSON fixtures + named bugs)
```

Each pattern folder is one package (`<pattern>.go`), its unit tests
(`<pattern>_test.go`), a `README.md` with the concept, trade-offs, API,
a usage snippet, common mistakes and how to run it, and a runnable demo in
`demo/main.go` (`package main`).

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

## Running the lessons

Every pattern has a small program that uses the lesson's exported API on a
readable example and prints one line per step (the main operations, an edge
case and an error path). Go cannot put a runnable `func main` in a library
package, so each demo is its own `package main` in `<pattern>/demo/main.go`,
next to the lesson it imports. Demos are deterministic (injected clocks and
sleepers, no network) and finish instantly.

```sh
go run ./behavioral/state/demo                 # one lesson
go run ./microservices/circuitbreaker/demo
make run-all                                   # every demo; stops at the first failure
```

`make test-unit` lists the demo packages as `[no test files]`; that is expected.
When you add a pattern, give it a `demo/main.go` too, and a "How to run"
section in its README.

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
* **Time is injected.** Breaker, proxy, retry and the other time-based
  microservice lessons (rate limiter, timeout, health check, service
  discovery, pub/sub, ...) take a clock (`func() time.Time`) or a sleeper
  (`func(time.Duration)`), so tests are deterministic and never sleep.
* **Concurrency.** Types that are naturally shared (singleton, proxy, event
  bus, circuit breaker, gateway, outbox store) are safe for concurrent use and
  pass `make race`; so is `flyweight.TreeFactory` (mutex). Others (editor
  history, state machine, facade subsystems, `Forest`, the bridge devices,
  the composite nodes) document that they are not.
* **Names drop the package prefix**, as Go style asks: `servicediscovery.Registry`
  and `.Client`, `apicomposition.Composer`, `backendforfrontend.MobileBFF`,
  `pubsub.Broker`.
* **Zero values.** `featureflags.FlagDefinition`'s zero value has
  `Enabled == false`, which means killed; build one with
  `featureflags.NewFlagDefinition(name)`.

## Topics

| Group | Pattern | One-line idea |
|---|---|---|
| creational | [singleton](creational/singleton/README.md) | one lazily created, thread-safe `AppConfig` |
| creational | [factorymethod](creational/factorymethod/README.md) | `Factory.Create("email" / "sms" / "push")` returns a `Notifier` |
| creational | [abstractfactory](creational/abstractfactory/README.md) | `FactoryFor("dark")` returns a `WidgetFactory` whose `Button` and `Checkbox` always match |
| creational | [builder](creational/builder/README.md) | fluent `HTTPRequest` builder validated by `Build()` |
| creational | [prototype](creational/prototype/README.md) | deep `Clone()` and a prototype registry |
| structural | [adapter](structural/adapter/README.md) | legacy Fahrenheit sensor behind a Celsius interface |
| structural | [decorator](structural/decorator/README.md) | coffee + add-ons, each wrapping the last |
| structural | [facade](structural/facade/README.md) | `PlaceOrder` over inventory, payment, shipping |
| structural | [proxy](structural/proxy/README.md) | caching and protection proxies over a slow service |
| structural | [bridge](structural/bridge/README.md) | `BasicRemote` / `AdvancedRemote` over any `Device` (`Tv`, `Radio`) |
| structural | [composite](structural/composite/README.md) | `File` and `Directory` behind one sealed `Node` interface |
| structural | [flyweight](structural/flyweight/README.md) | `TreeFactory` shares `*TreeType`; `Forest.MemoryEstimate()` |
| behavioral | [strategy](behavioral/strategy/README.md) | regular / percentage / bulk pricing |
| behavioral | [observer](behavioral/observer/README.md) | in-process `EventBus` with ordered delivery |
| behavioral | [command](behavioral/command/README.md) | text editor commands with undo/redo |
| behavioral | [state](behavioral/state/README.md) | order lifecycle, one type per state |
| behavioral | [chainofresponsibility](behavioral/chainofresponsibility/README.md) | expense approval chain, `Approve(head, amount)` |
| behavioral | [iterator](behavioral/iterator/README.md) | generic `Iterator[T]`, playlist iterators, lazy paged API |
| behavioral | [mediator](behavioral/mediator/README.md) | `ChatRoom` routing broadcasts and direct messages |
| behavioral | [memento](behavioral/memento/README.md) | `Editor` snapshots in a generic bounded `History[S]` |
| behavioral | [templatemethod](behavioral/templatemethod/README.md) | `DataExporter.Export` fixes the steps; CSV and Markdown formats fill them in |
| behavioral | [visitor](behavioral/visitor/README.md) | tax, shipping and weight visitors over a cart (double dispatch) |
| behavioral | [interpreter](behavioral/interpreter/README.md) | arithmetic rules: tokenizer, recursive-descent parser, `Eval` / `String` |
| microservices | [apigateway](microservices/apigateway/README.md) | longest-prefix routing, request ids, real HTTP |
| microservices | [servicediscovery](microservices/servicediscovery/README.md) | registry, heartbeats + TTL, client-side round robin |
| microservices | [apicomposition](microservices/apicomposition/README.md) | required/optional parts, partial responses |
| microservices | [backendforfrontend](microservices/backendforfrontend/README.md) | mobile vs web shaping of one catalog |
| microservices | [pubsub](microservices/pubsub/README.md) | topics, wildcards, per-subscription queues, ack, redelivery |
| microservices | [circuitbreaker](microservices/circuitbreaker/README.md) | CLOSED / OPEN / HALF_OPEN with an injected clock |
| microservices | [retry](microservices/retry/README.md) | capped exponential backoff, injected sleeper, jitter hook |
| microservices | [bulkhead](microservices/bulkhead/README.md) | one pool of slots + FIFO queue per dependency, registry |
| microservices | [ratelimiter](microservices/ratelimiter/README.md) | token bucket per API key, integer milli-tokens, overrides |
| microservices | [timeout](microservices/timeout/README.md) | time limiter and deadline propagation on a manual clock |
| microservices | [fallback](microservices/fallback/README.md) | generic primary -> last known good -> default chain |
| microservices | [healthcheck](microservices/healthcheck/README.md) | liveness vs readiness, UP / DEGRADED / DOWN, TTL cache |
| microservices | [saga](microservices/saga/README.md) | orchestrated steps with reverse-order compensation |
| microservices | [outbox](microservices/outbox/README.md) | atomic save + event, relay, idempotent consumer |
| microservices | [databaseperservice](microservices/databaseperservice/README.md) | private stores, credit checked through the owner's API |
| microservices | [cqrs](microservices/cqrs/README.md) | write model + events + projected list view |
| microservices | [eventsourcing](microservices/eventsourcing/README.md) | replayed bank account, optimistic concurrency |
| microservices | [idempotentconsumer](microservices/idempotentconsumer/README.md) | id recorded with the effect, retention window |
| microservices | [deadletterqueue](microservices/deadletterqueue/README.md) | bounded retries at the tail, DLQ, redrive |
| microservices | [sidecar](microservices/sidecar/README.md) | auth, request ids, one GET retry and metrics in a proxy next to the app |
| microservices | [stranglerfig](microservices/stranglerfig/README.md) | route-by-route migration with shadow mode and rollback |
| microservices | [bluegreen](microservices/bluegreen/README.md) | idle-side deploy, health check, atomic switch, instant rollback |
| microservices | [canary](microservices/canary/README.md) | stable FNV-1a buckets, staged rollout, automatic rollback |
| microservices | [featureflags](microservices/featureflags/README.md) | fixed rule order, kill switch, percentage rollout, reasons |
| microservices | [distributedtracing](microservices/distributedtracing/README.md) | spans, W3C traceparent, trace tree and critical path |
| microservices | [logaggregation](microservices/logaggregation/README.md) | JSON + key=value lines into one record, queries |
| microservices | [correlationid](microservices/correlationid/README.md) | validated X-Correlation-ID in every log line and call |

## What the integration tests cover

| File | Patterns |
|---|---|
| `gateway_resilience_test.go` | gateway -> retry -> circuit breaker -> flaky backend (503 while open, 200 after reset) |
| `saga_facade_test.go` | saga steps on the facade's subsystems; failed payment restores stock |
| `outbox_observer_test.go` | outbox relay -> event bus -> idempotent consumer, with a lost ack and repeated relay runs |
| `command_state_test.go` | commands (with mementos) driving the order state machine, undo/redo |
| `checkout_flow_test.go` | decorator + strategy + builder + factory method in one checkout |
| `gateway_http_test.go` | the gateway over real localhost HTTP (`net/http/httptest`) |
| `themed_file_browser_test.go` | composite tree rendered by abstract-factory widgets; an observer event switches the theme |
| `remote_events_test.go` | bridge remotes publish device status on the observer event bus |
| `forest_map_test.go` | flyweight forests share one `TreeFactory`; exported as a composite file tree |
| `chain_iterator_test.go` | approval chain walked with `ForwardIterator` / `FilterIterator` |
| `chat_memento_test.go` | chat drafts with undo; a rejected send restores the draft |
| `memento_command_test.go` | command `History` driving snapshot-based commands on the memento `Editor` |
| `cart_report_export_test.go` | visitor tax and shipping per item exported as CSV and Markdown by the template-method exporters |
| `expression_rules_test.go` | interpreter rules as a strategy `PricingStrategy` (checked at load by walking the tree), and shipping rules in a new visitor |
| `resilience_path_test.go` | rate limiter -> bulkhead -> deadline -> fallback (four scenarios), plus fallback over retry -> circuit breaker with a DEGRADED health component |
| `order_flow_data_patterns_test.go` | database per service -> event sourcing -> dead letter queue -> idempotent consumer -> CQRS view (duplicate and poison message, redrive) |
| `outbox_dead_letter_queue_test.go` | outbox relay -> work queue with DLQ -> idempotent consumer (lost ack, blocked customer) |
| `bff_discovery_composition_test.go` | gateway -> mobile BFF -> service discovery -> API composition, `order.viewed` through pub/sub; one request over real HTTP (`httptest`) |
| `release_pipeline_test.go` | strangler fig -> sidecar -> feature flag -> canary (automatic rollback, then 1..100 %) -> blue/green cut-over and rollback |
| `strangler_gateway_breaker_test.go` | API gateway -> strangler router -> circuit breaker: 503 while open, rollback to legacy, re-migrate |
| `observability_stack_test.go` | correlation id + tracing + log aggregation across gateway -> orders -> payments |
| `saga_observability_test.go` | saga steps and compensations traced and logged with one correlation id |

The regression suite replays all 42 files in `../fixtures/regression/` and
adds named tests for easy-to-reintroduce bugs (retry delay overflow, sleeping
after the last attempt, `/usersx` routed to `/users`, a failed half-open trial
not restarting the timeout, shallow prototype clones, a deadlocking event bus,
an outbox relay that reorders events). The newer groups keep their fixtures
and named bugs in their own files:

| Group | Fixtures | Named bugs |
|---|---|---|
| abstract factory, bridge, composite, flyweight | `abstractfactory_test.go`, `bridge_test.go`, `composite_test.go`, `flyweight_test.go` (helpers in `gof1_helpers_test.go`) | same files: a channel-down that reached channel 0 through Go's signed `%`, an ancestor added under its descendant, a flyweight cache key built by concatenation |
| chain of responsibility, iterator, mediator, memento | `gof2_fixtures_test.go` | `gof2_bugs_test.go` |
| template method, visitor, interpreter | `gof3_test.go` | `gof3_bugs_test.go` |
| resilience (bulkhead ... healthcheck) | `resilience_test.go` | same file, e.g. `TestRegressionRateLimiterRetryAfterRoundsUp` |
| data (databaseperservice ... deadletterqueue) | `microservices_data_test.go` | `microservices_data_bugs_test.go`: an id recorded before the effect, a poison message blocking the queue, a redrive that keeps the old attempt count |
| communication (servicediscovery ... pubsub) | `communication_test.go` | `communication_bugs_test.go`: a late heartbeat reviving an instance, a wildcard matching extra segments |
| deployment (sidecar ... featureflags) | `deployment_test.go` | `deployment_bugs_test.go`: a retried POST, a canary rolled back at exactly its threshold, a missing attribute matching an empty rule |
| observability (tracing, logs, correlation id) | `observability_test.go` | `observability_bugs_test.go`, e.g. `TestRegressionJSONLineWithTrailingGarbageIsDropped` |

Helper functions in `tests/regression/` share one package, so each group's
helpers carry a prefix (`gof1*`, `data*`, `dep*`, `obs*`) to avoid name clashes.
