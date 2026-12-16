# Design patterns in R

Classic GoF patterns and microservice resilience patterns, written in idiomatic R with
[R6](https://r6.r-lib.org/) classes for stateful objects and plain functions (closures)
everywhere else. Every pattern has its own folder with the code and a README; the same
folder names exist in the Java, Python, Node.js, Go and Rust versions of this repo.

## Layout

```
designpatterns/r/
├── load_all.R                 sources every topic file in a fixed order
├── run_tests.R                Rscript run_tests.R unit|integration|regression
├── Makefile                   test-unit, test-integration, test-regression, test
├── creational/
│   ├── singleton/             singleton.R      README.md
│   ├── factorymethod/         factorymethod.R  README.md
│   ├── builder/               builder.R        README.md
│   └── prototype/             prototype.R      README.md
├── structural/
│   ├── adapter/  decorator/  facade/  proxy/
├── behavioral/
│   ├── strategy/  observer/  command/  state/
├── microservices/
│   ├── apigateway/  circuitbreaker/  retry/  saga/  outbox/
└── tests/
    ├── unit/                  test-<topic>.R, one per pattern
    ├── integration/           several patterns working together
    └── regression/            shared JSON fixtures + named bug regressions
```

Shared golden cases live one level up in `../fixtures/regression/*.json` and are read
by all six languages.

## Prerequisites

* R 4.1 or newer (developed on R 4.3)
* Packages: `R6`, `testthat` (3.x), `jsonlite`

```r
install.packages(c("R6", "testthat", "jsonlite"))
```

## Running

From this folder:

```
make test-unit          # one pattern at a time
make test-integration   # patterns composed together
make test-regression    # fixtures + named bug regressions
make test               # all three
```

or directly `Rscript run_tests.R unit`. Each run prints a summary such as
`[unit] 106 tests, 286 expectations, 0 failed, 0 errored, 0 skipped, 0 warnings` and exits non-zero
on any failure, error or warning, so `make` stops.

To play with the code interactively:

```r
source("load_all.R")
order_coffee("espresso", c("milk", "whip"))$description()
```

## How the tests are wired

`run_tests.R` sources `load_all.R` into one environment and runs
`testthat::test_dir()` on `tests/<suite>` with that environment as the parent of every
test file. No package build is needed, and the code stays in the topic folders
(R packages would require everything to sit in a flat `R/` directory, which would break
the cross-language layout). The runner also defines `load_fixture(name)`, which reads
`../fixtures/regression/<name>.json` with `jsonlite::fromJSON(simplifyVector = FALSE)`
so JSON arrays stay lists and `null` stays `NULL`.

## R-specific notes

* **R6 for objects with state, functions otherwise.** Strategy is just closures; retry
  policy is an immutable S3 list; saga steps are S3 lists of functions.
* **Errors** are `stop()` with classed conditions built by base R's
  `errorCondition(message, class = "...")`, so callers can catch exactly
  `invalid_transition_error` or `circuit_open_error` with `tryCatch()`. A condition may
  carry extra fields (the circuit breaker's `status = 503L`), which the API gateway uses
  to choose the HTTP status.
* **Reference vs value semantics.** R6 objects and environments are references; lists
  and vectors are copied on modify. The builder's product, the outbox snapshots and the
  observer's delivery snapshot all rely on copy-on-modify. Prototype shows where R6's
  `clone(deep = TRUE)` stops (lists of R6 objects, environments).
* **Lazy evaluation.** Function arguments are promises. A closure that captures an
  unevaluated argument sees whatever the expression means *later*; constructors here
  validate their arguments, which forces them. See the observer fixture runner and the
  named regression tests.
* **Money** is whole cents stored as doubles: R integers overflow at 2^31 - 1, and
  `round()` uses banker's rounding.
* **No threads, no HTTP server.** R runs R code on one thread, so the singleton needs no
  lock (parallel workers are separate processes). Base R has no HTTP server, so the API
  gateway is tested in-process only; the other languages add a localhost HTTP test.
* **Time is injected.** Circuit breaker and caching proxy take a `clock()` function,
  retry takes `sleep(ms)`; no test sleeps.

## Topics

| Category | Pattern | Code | Key idea |
|---|---|---|---|
| Creational | [Singleton](creational/singleton/README.md) | `singleton.R` | One `AppConfig` per process, lazy, test-only reset |
| Creational | [Factory Method](creational/factorymethod/README.md) | `factorymethod.R` | Notifier by channel name; registry of constructors |
| Creational | [Builder](creational/builder/README.md) | `builder.R` | Fluent `HttpRequestBuilder`, validation in `build()` |
| Creational | [Prototype](creational/prototype/README.md) | `prototype.R` | Deep-copying documents; prototype registry |
| Structural | [Adapter](structural/adapter/README.md) | `adapter.R` | Fahrenheit legacy sensor behind a Celsius interface |
| Structural | [Decorator](structural/decorator/README.md) | `decorator.R` | Coffee add-ons that wrap a beverage |
| Structural | [Facade](structural/facade/README.md) | `facade.R` | `place_order()` over inventory, payment, shipping |
| Structural | [Proxy](structural/proxy/README.md) | `proxy.R` | Caching and access-control proxies |
| Behavioral | [Strategy](behavioral/strategy/README.md) | `strategy.R` | Pricing rules as closures |
| Behavioral | [Observer](behavioral/observer/README.md) | `observer.R` | In-process `EventBus` |
| Behavioral | [Command](behavioral/command/README.md) | `command.R` | Editor commands with undo/redo |
| Behavioral | [State](behavioral/state/README.md) | `state.R` | Order lifecycle, one class per state |
| Microservices | [API Gateway](microservices/apigateway/README.md) | `apigateway.R` | Longest-prefix routing, request ids, error mapping |
| Microservices | [Circuit Breaker](microservices/circuitbreaker/README.md) | `circuitbreaker.R` | CLOSED / OPEN / HALF_OPEN with injected clock |
| Microservices | [Retry](microservices/retry/README.md) | `retry.R` | Capped exponential backoff, injected sleeper and jitter |
| Microservices | [Saga](microservices/saga/README.md) | `saga.R` | Orchestrated steps with reverse compensation |
| Microservices | [Outbox](microservices/outbox/README.md) | `outbox.R` | Atomic write + relay + idempotent consumer |

## Integration tests

| File | What it composes |
|---|---|
| `test-gateway-retry-breaker.R` | Gateway → retry → circuit breaker → flaky backend: 502, then 503 while open, then 200 after the timeout |
| `test-saga-facade.R` | Saga steps calling the facade's subsystems; declined payment restores stock |
| `test-outbox-observer.R` | Outbox relay → EventBus → idempotent consumer, with relay re-runs, failed publishes and lost acks |
| `test-command-state.R` | Commands driving the order state machine, with undo/redo |
| `test-coffee-shop-flow.R` | Decorator + Strategy (from the Singleton config) + Factory Method + Builder |
| `test-gateway-proxy-adapter.R` | Gateway → caching / access-control proxies, and an adapted sensor (stands in for the HTTP test) |
