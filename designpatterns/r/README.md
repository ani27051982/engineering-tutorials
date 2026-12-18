# Design patterns in R

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/r--designpatterns-r.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/r.yml)

Fifty patterns, twenty-three classic GoF patterns and twenty-seven microservice patterns
(communication, resilience, data, deployment and observability), written in idiomatic R with
[R6](https://r6.r-lib.org/) classes for stateful objects and plain functions (closures)
everywhere else. Every pattern has its own folder with the code and a README; the same
folder names exist in the Java, Python, Node.js, Go and Rust versions of this repo.

## Layout

```
designpatterns/r/
├── load_all.R                 sources every topic file in a fixed order
├── run_tests.R                Rscript run_tests.R unit|integration|regression
├── Makefile                   test-unit, test-integration, test-regression, test, run-all
├── creational/
│   ├── singleton/             singleton.R      README.md   (each <pattern>.R ends with a demo)
│   ├── factorymethod/         factorymethod.R  README.md
│   ├── abstractfactory/       abstractfactory.R  README.md
│   ├── builder/               builder.R        README.md
│   └── prototype/             prototype.R      README.md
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
`[unit] 392 tests, 1276 expectations, 0 failed, 0 errored, 0 skipped, 0 warnings` and exits non-zero
on any failure, error or warning, so `make` stops.

To play with the code interactively:

```r
source("load_all.R")
order_coffee("espresso", c("milk", "whip"))$description()
```

## Running the lessons

Every lesson file ends with a small demo that builds the lesson's objects, walks through
the main operations, an edge case and an error path, and prints one line per step. Run
one lesson with `Rscript` (from this folder, or with the path from anywhere):

```bash
cd designpatterns/r
Rscript creational/singleton/singleton.R
```

Run every demo, stopping at the first failure:

```bash
make run-all
```

The demo is a block at the end of the file guarded by `if (sys.nframe() == 0L)`. Only a
file executed at the top level by `Rscript` has no enclosing call frame; `source()`,
`sys.source()`, `load_all.R` and `run_tests.R` evaluate the file inside a call, so they
skip the block. The block finds `load_all.R` by walking up from the script's own path,
loads every lesson into a `local()` scope (so the demo adds no global names) and uses
the injected clocks and sleepers of the microservice lessons, so every demo is
deterministic and finishes instantly. `tests/unit/test-main-programs.R` checks that every
lesson folder has exactly one such demo and that loading a lesson never runs it.

## Adding a lesson

1. Create `<category>/<pattern>/<pattern>.R` and a `README.md` next to it.
2. Add the file to `DESIGN_PATTERN_FILES` in `load_all.R`.
3. Give it a demo: end the file with the guarded `if (sys.nframe() == 0L) local({ ... })`
   block (copy one from another lesson) and add a `## How to run` section to its README.
4. Add unit tests (`tests/unit/test-<pattern>.R`) and, if it has a fixture, a regression test.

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
* **Time is injected.** Circuit breaker, caching proxy and the other time-based
  microservice lessons (rate limiter, timeout, health check, service discovery, pub/sub,
  ...) take a `clock()` function, retry takes `sleep(ms)`; no test sleeps.
* **Load order matters for a few files.** `sidecar.R`, `stranglerfig.R`, `bluegreen.R`
  and `canary.R` use `http_response()` (and `stranglerfig.R` also `prefix_matches()`)
  from `apigateway.R`, and `featureflags.R` uses `stable_bucket()` from `canary.R`;
  `load_all.R` sources them in that order.
* **Reserved words and strings.** `next` is reserved, so iterators use `next_item()`.
  Sorting that must match the other languages uses `sort(method = "radix")` (byte order,
  not the locale's), and validators anchor regular expressions with `\z` because PCRE's
  `$` also matches before a final newline.

## Topics

| Category | Pattern | Code | Key idea |
|---|---|---|---|
| Creational | [Singleton](creational/singleton/README.md) | `singleton.R` | One `AppConfig` per process, lazy, test-only reset |
| Creational | [Factory Method](creational/factorymethod/README.md) | `factorymethod.R` | Notifier by channel name; registry of constructors |
| Creational | [Abstract Factory](creational/abstractfactory/README.md) | `abstractfactory.R` | `factory_for(theme)` returns a family whose widgets always match |
| Creational | [Builder](creational/builder/README.md) | `builder.R` | Fluent `HttpRequestBuilder`, validation in `build()` |
| Creational | [Prototype](creational/prototype/README.md) | `prototype.R` | Deep-copying documents; prototype registry |
| Structural | [Adapter](structural/adapter/README.md) | `adapter.R` | Fahrenheit legacy sensor behind a Celsius interface |
| Structural | [Decorator](structural/decorator/README.md) | `decorator.R` | Coffee add-ons that wrap a beverage |
| Structural | [Facade](structural/facade/README.md) | `facade.R` | `place_order()` over inventory, payment, shipping |
| Structural | [Proxy](structural/proxy/README.md) | `proxy.R` | Caching and access-control proxies |
| Structural | [Bridge](structural/bridge/README.md) | `bridge.R` | Remotes over any `Device` (`Tv`, `Radio`) |
| Structural | [Composite](structural/composite/README.md) | `composite.R` | `File` and `Directory` behind one `Node` class |
| Structural | [Flyweight](structural/flyweight/README.md) | `flyweight.R` | `TreeFactory` shares `TreeType` objects; memory estimate |
| Behavioral | [Strategy](behavioral/strategy/README.md) | `strategy.R` | Pricing rules as closures |
| Behavioral | [Observer](behavioral/observer/README.md) | `observer.R` | In-process `EventBus` |
| Behavioral | [Command](behavioral/command/README.md) | `command.R` | Editor commands with undo/redo |
| Behavioral | [State](behavioral/state/README.md) | `state.R` | Order lifecycle, one class per state |
| Behavioral | [Chain of Responsibility](behavioral/chainofresponsibility/README.md) | `chainofresponsibility.R` | Expense approval chain with the path walked |
| Behavioral | [Iterator](behavioral/iterator/README.md) | `iterator.R` | Playlist iterators and a lazily paged API |
| Behavioral | [Mediator](behavioral/mediator/README.md) | `mediator.R` | Chat room routing every message |
| Behavioral | [Memento](behavioral/memento/README.md) | `memento.R` | Editor snapshots sealed with a key, bounded `History` |
| Behavioral | [Template Method](behavioral/templatemethod/README.md) | `templatemethod.R` | `DataExporter$export()` fixes the steps; CSV and Markdown fill them in |
| Behavioral | [Visitor](behavioral/visitor/README.md) | `visitor.R` | Tax, shipping and weight visitors over a cart |
| Behavioral | [Interpreter](behavioral/interpreter/README.md) | `interpreter.R` | Arithmetic rules: tokenizer, parser, R6 expression tree |
| Microservices | [API Gateway](microservices/apigateway/README.md) | `apigateway.R` | Longest-prefix routing, request ids, error mapping |
| Microservices | [Service Discovery](microservices/servicediscovery/README.md) | `servicediscovery.R` | Registry, heartbeats + TTL, round-robin client |
| Microservices | [API Composition](microservices/apicomposition/README.md) | `apicomposition.R` | Required/optional parts, partial responses |
| Microservices | [Backend for Frontend](microservices/backendforfrontend/README.md) | `backendforfrontend.R` | Mobile vs web shaping of one catalog |
| Microservices | [Publish-Subscribe](microservices/pubsub/README.md) | `pubsub.R` | Topics, wildcards, per-subscription queues, ack, redelivery |
| Microservices | [Circuit Breaker](microservices/circuitbreaker/README.md) | `circuitbreaker.R` | CLOSED / OPEN / HALF_OPEN with injected clock |
| Microservices | [Retry](microservices/retry/README.md) | `retry.R` | Capped exponential backoff, injected sleeper and jitter |
| Microservices | [Bulkhead](microservices/bulkhead/README.md) | `bulkhead.R` | One pool of slots + FIFO queue per dependency, registry |
| Microservices | [Rate Limiter](microservices/ratelimiter/README.md) | `ratelimiter.R` | Token bucket per API key, milli-tokens, overrides |
| Microservices | [Timeout](microservices/timeout/README.md) | `timeout.R` | Time limiter and deadline propagation on a manual clock |
| Microservices | [Fallback](microservices/fallback/README.md) | `fallback.R` | Primary → last known good → static default |
| Microservices | [Health Check](microservices/healthcheck/README.md) | `healthcheck.R` | Liveness vs readiness, UP / DEGRADED / DOWN, TTL cache |
| Microservices | [Saga](microservices/saga/README.md) | `saga.R` | Orchestrated steps with reverse compensation |
| Microservices | [Outbox](microservices/outbox/README.md) | `outbox.R` | Atomic write + relay + idempotent consumer |
| Microservices | [Database per Service](microservices/databaseperservice/README.md) | `databaseperservice.R` | Private stores; credit checked through the owner's API |
| Microservices | [CQRS](microservices/cqrs/README.md) | `cqrs.R` | Write model, events, projected list view |
| Microservices | [Event Sourcing](microservices/eventsourcing/README.md) | `eventsourcing.R` | Replayed bank account, optimistic concurrency |
| Microservices | [Idempotent Consumer](microservices/idempotentconsumer/README.md) | `idempotentconsumer.R` | Id recorded with the effect, retention window |
| Microservices | [Dead Letter Queue](microservices/deadletterqueue/README.md) | `deadletterqueue.R` | Bounded retries at the tail, DLQ, redrive |
| Microservices | [Sidecar](microservices/sidecar/README.md) | `sidecar.R` | Auth, request ids, one GET retry and metrics in a proxy next to the app |
| Microservices | [Strangler Fig](microservices/stranglerfig/README.md) | `stranglerfig.R` | Route-by-route migration with shadow mode and rollback |
| Microservices | [Blue/Green](microservices/bluegreen/README.md) | `bluegreen.R` | Idle-side deploy, health check, atomic switch, instant rollback |
| Microservices | [Canary](microservices/canary/README.md) | `canary.R` | FNV-1a buckets without 2^53 or `bitwXor` traps, staged rollout, auto rollback |
| Microservices | [Feature Flags](microservices/featureflags/README.md) | `featureflags.R` | Fixed rule order, kill switch, percentage rollout, reasons |
| Microservices | [Distributed Tracing](microservices/distributedtracing/README.md) | `distributedtracing.R` | Spans, W3C traceparent, trace tree and critical path |
| Microservices | [Log Aggregation](microservices/logaggregation/README.md) | `logaggregation.R` | JSON + key=value lines into one record, dropped-line count, queries |
| Microservices | [Correlation ID](microservices/correlationid/README.md) | `correlationid.R` | Validated X-Correlation-ID in every log line, call and response |

## Integration tests

| File | What it composes |
|---|---|
| `test-gateway-retry-breaker.R` | Gateway → retry → circuit breaker → flaky backend: 502, then 503 while open, then 200 after the timeout |
| `test-saga-facade.R` | Saga steps calling the facade's subsystems; declined payment restores stock |
| `test-outbox-observer.R` | Outbox relay → EventBus → idempotent consumer, with relay re-runs, failed publishes and lost acks |
| `test-command-state.R` | Commands driving the order state machine, with undo/redo |
| `test-coffee-shop-flow.R` | Decorator + Strategy (from the Singleton config) + Factory Method + Builder |
| `test-gateway-proxy-adapter.R` | Gateway → caching / access-control proxies, and an adapted sensor (stands in for the HTTP test) |
| `test-themed-file-browser.R` | Composite tree rendered by Abstract Factory widgets; an EventBus event switches the theme (an unknown theme error reaches the publisher) |
| `test-remote-events.R` | Bridge remotes publish device status on the EventBus |
| `test-forest-map.R` | Flyweight forests share one TreeFactory; exported as a Composite file tree |
| `test-chain-iterator.R` | Approval chain walked with `ForwardIterator` / `FilterIterator` |
| `test-chat-memento.R` | Chat drafts with undo (memento) sent through the `ChatRoom`; rejected sends restore the draft |
| `test-memento-command.R` | `CommandHistory` driving snapshot-based commands on the memento `Editor` |
| `test-cart-report-export.R` | Visitor tax and shipping per item exported as CSV and Markdown by the Template Method exporters |
| `test-expression-rules.R` | Interpreter rules as Strategy closures, and per-kind shipping rules in a new Visitor |
| `test-resilience-request-path.R` | Rate limiter → bulkhead → timeout (deadline) → fallback; saturated bulkhead makes readiness DEGRADED |
| `test-fallback-circuitbreaker.R` | Fallback over retry → circuit breaker; the open breaker is a DEGRADED health component |
| `test-order-flow-data-patterns.R` | Database per service → event sourcing → DLQ → idempotent consumer → CQRS view, with a duplicate and a poison message |
| `test-outbox-dead-letter-queue.R` | Outbox relay → work queue with DLQ → idempotent consumer, with a lost ack and a blocked customer |
| `test-bff-discovery-composition.R` | Gateway → mobile BFF → service discovery → API composition, `order.viewed` through pub/sub (in process) |
| `test-release-pipeline.R` | Strangler fig → sidecar → feature flag → canary (automatic rollback, then 1..100 %) → blue/green cut-over and rollback |
| `test-strangler-gateway-breaker.R` | Gateway → strangler router → circuit breaker: 502, 503 while open, rollback to legacy, re-migrate |
| `test-observability-stack.R` | Correlation id + tracing + log aggregation across gateway → orders → payments |
| `test-saga-observability.R` | Saga steps and compensations traced and logged with one correlation id |

## Regression tests

Every case in the 42 shared fixture files is replayed:

* `test-fixture-<name>.R`, one file per fixture, for the original nine (decorator,
  strategy, observer, command, state, apigateway, circuitbreaker, retry, saga) and for
  abstractfactory, bridge, composite, flyweight, chainofresponsibility, iterator,
  mediator, memento, templatemethod, visitor, interpreter, bulkhead, ratelimiter,
  timeout, fallback, healthcheck, servicediscovery, apicomposition, backendforfrontend,
  pubsub, distributedtracing, logaggregation and correlationid;
* `test-fixture-microservices-data.R` (databaseperservice, cqrs, eventsourcing,
  idempotentconsumer, deadletterqueue) and `test-fixture-deployment.R` (sidecar,
  stranglerfig, bluegreen, canary, featureflags), one file per group.

Named bug tests: `test-named-bugs.R` for the original lessons, then
`test-named-bugs-gof1.R` (including the R-only bug "`paste0('dir/', character())`
returned `'dir/'`"), `test-named-bugs-gof2.R`, `test-named-bugs-gof3.R`,
`test-named-bugs-resilience.R`, `test-named-bugs-microservices-data.R`,
`test-named-bugs-communication.R`, `test-named-bugs-deployment.R` and
`test-observability-bugs.R`.
