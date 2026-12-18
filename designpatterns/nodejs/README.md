# Design patterns in Node.js

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/nodejs--designpatterns-nodejs.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/nodejs.yml)

Fifty patterns (twenty-three classic Gang of Four plus twenty-seven
microservices patterns), each in its own folder with a commented
implementation, a README and unit, integration and regression tests. The same folders exist in every language of
this repo (see `../../CONTRIBUTING.md`), so you can compare
`creational/builder` here with `../java/creational/builder`.

Modern JavaScript only: ES modules, private `#fields`, `async`/`await`,
JSDoc on every public type and function. **Zero dependencies**: tests use the
built-in `node:test` runner and `node:assert/strict`.

## Layout

```
designpatterns/nodejs/
├── creational/
│   ├── singleton/        app-config.js            AppConfig singleton + test-only reset
│   ├── factorymethod/    notification-factory.js  email / sms / push notifiers by channel
│   ├── abstractfactory/  widget-factory.js        light / dark widget families, LoginDialog (abstractfactory.json)
│   ├── builder/          http-request-builder.js  validated, immutable HttpRequest
│   └── prototype/        document-prototype.js    deep clone + prototype registry
├── structural/
│   ├── adapter/          temperature-adapter.js   Fahrenheit sensor -> Celsius interface
│   ├── decorator/        coffee.js                coffee add-ons (decorator.json)
│   ├── facade/           order-facade.js          inventory + payment + shipping
│   ├── proxy/            data-proxy.js            caching and access-control proxies
│   ├── bridge/           remote.js                BasicRemote / AdvancedRemote over Tv, Radio (bridge.json)
│   ├── composite/        file-system.js           Node, File, Directory (composite.json)
│   └── flyweight/        forest.js                TreeType, TreeFactory, Tree, Forest (flyweight.json)
├── behavioral/
│   ├── strategy/         pricing-strategy.js      regular / percentage / bulk (strategy.json)
│   ├── observer/         event-bus.js             pub/sub bus (observer.json)
│   ├── command/          text-editor.js           undo / redo (command.json)
│   ├── state/            order-state.js           order lifecycle (state.json)
│   ├── chainofresponsibility/ approval-chain.js  expense approval (chainofresponsibility.json)
│   ├── iterator/         playlist.js              playlist + paged iterators (iterator.json)
│   ├── mediator/         chat-room.js             chat room mediator (mediator.json)
│   ├── memento/          editor-memento.js        editor snapshots (memento.json)
│   ├── templatemethod/   data-exporter.js         CSV / Markdown exporters (templatemethod.json)
│   ├── visitor/          shopping-cart.js         tax / shipping / weight visitors (visitor.json)
│   └── interpreter/      expression.js            tokenizer, parser, expression tree (interpreter.json)
├── microservices/
│   ├── apigateway/       api-gateway.js           routing, request ids, node:http server
│   ├── servicediscovery/ service-discovery.js     registry, heartbeats, round-robin client
│   ├── apicomposition/   api-composition.js       concurrent fan-out, partial responses
│   ├── backendforfrontend/ backend-for-frontend.js  mobile and web BFFs over one catalog
│   ├── pubsub/           pubsub.js                topics, wildcards, ack, redelivery
│   ├── circuitbreaker/   circuit-breaker.js       CLOSED / OPEN / HALF_OPEN
│   ├── retry/            retry.js                 exponential backoff
│   ├── bulkhead/         bulkhead.js              one pool + FIFO queue per dependency
│   ├── ratelimiter/      rate-limiter.js          token bucket per API key
│   ├── timeout/          timeout.js               time limiter + request deadline
│   ├── fallback/         fallback.js              primary -> last known good -> default
│   ├── healthcheck/      health-check.js          liveness vs readiness
│   ├── saga/             saga.js                  orchestrated saga with compensation
│   ├── outbox/           outbox.js                transactional outbox + idempotent consumer
│   ├── databaseperservice/ database-per-service.js  private stores per service
│   ├── cqrs/             cqrs.js                  write model, projector, list view
│   ├── eventsourcing/    event-sourcing.js        event store + replayed bank account
│   ├── idempotentconsumer/ idempotent-consumer.js  de-duplication with a retention window
│   ├── deadletterqueue/  dead-letter-queue.js     bounded retries, DLQ, redrive
│   ├── sidecar/          sidecar.js               auth, request ids, GET retry, metrics
│   ├── stranglerfig/     strangler-router.js      shadow / migrate / rollback per route
│   ├── bluegreen/        blue-green.js            two environments, atomic switch
│   ├── canary/           canary-release.js        staged rollout + stable-hash.js (FNV-1a)
│   ├── featureflags/     feature-flags.js         rule order, kill switch, rollout
│   ├── distributedtracing/ distributed-tracing.js  spans, traceparent, trace tree
│   ├── logaggregation/   log-aggregation.js       JSON + key=value parsing, queries
│   └── correlationid/    correlation-id.js        correlation id middleware
├── tests/
│   ├── helpers/fixtures.js       loads ../fixtures/regression/<name>.json
│   ├── unit/*.test.js            one file per pattern (+ main-programs.test.js: every demo runs)
│   ├── integration/*.test.js     patterns working together (incl. real HTTP)
│   └── regression/*.test.js      shared fixtures + named bug regressions
├── Makefile
├── package.json
└── README.md
```

Each topic folder holds one module plus a `README.md` (concept, when to use,
trade-offs, API, usage, common mistakes, how to run). Each module ends with a
runnable `main()` demo (see [Running the lessons](#running-the-lessons)).

## Prerequisites

- Node.js 22 or newer (`node --version`). Nothing to install: no
  `npm install` step.
- GNU Make for the `make` targets (or use the `npm run` scripts).

## Running the lessons

Every lesson file ends with a `main()` that runs a short, deterministic demo of
that pattern (small inputs, one edge case, one caught error) and prints one
line per step. It is guarded by
`if (process.argv[1] === import.meta.filename) main();`, so it runs only when
you start the file with `node`; importing the module (tests, other lessons)
does not run it. From this folder:

```sh
node creational/builder/http-request-builder.js   # one lesson
make run-all                                      # every lesson, stops at the first failure
```

The microservice demos use the lessons' injectable clocks and sleepers, so
nothing waits on real time, and none of them opens a network port.
`tests/unit/main-programs.test.js` runs every demo and fails if one exits
non-zero, prints nothing, or if a lesson folder has no `main()`.

## Running the tests

| What | Make | npm |
|---|---|---|
| Unit: one pattern at a time, edge cases and errors | `make test-unit` | `npm run test:unit` |
| Integration: several patterns together | `make test-integration` | `npm run test:integration` |
| Regression: shared JSON fixtures + named bugs | `make test-regression` | `npm run test:regression` |
| Everything | `make test` | `npm test` |

Run one file while working on a pattern:

```sh
node --test tests/unit/circuitbreaker.test.js
node --test --test-name-pattern="half-open" tests/unit/circuitbreaker.test.js
```

### What the integration tests cover

| File | Patterns |
|---|---|
| `gateway-resilience.test.js` | gateway → retry → circuit breaker → flaky backend: 503 while open, recovery after the timeout |
| `saga-facade.test.js` | saga steps call the facade's inventory / payment / shipping; a declined payment restores stock |
| `outbox-eventbus.test.js` | outbox relay → EventBus → idempotent consumer, with a failed publish and a lost acknowledgement |
| `command-state.test.js` | command objects drive the order state machine with undo / redo |
| `checkout-composition.test.js` | factory + decorator + strategy + builder in one checkout |
| `gateway-http.test.js` | the gateway over real HTTP on `127.0.0.1` with `node:http` |
| `themed-file-browser.test.js` | composite file tree rendered by abstract-factory widgets; an EventBus event switches the theme |
| `remote-events.test.js` | bridge remotes publish device status on the EventBus |
| `forest-map.test.js` | flyweight forests share one TreeFactory; the map is exported as a composite file tree |
| `chain-iterator.test.js` | the approval chain walked with `ForwardIterator` / `FilterIterator` |
| `chat-memento.test.js` | chat drafts edited in the memento `Editor`; a rejected send restores the draft |
| `memento-command.test.js` | `CommandHistory` drives snapshot-based commands on the memento `Editor` |
| `cart-report-export.test.js` | visitor tax and shipping per item exported through the CSV and Markdown exporters |
| `expression-rules.test.js` | interpreter rules as a strategy-lesson pricing strategy, and shipping rules in a new visitor |
| `resilience-request-path.test.js` | rate limiter → bulkhead → timeout (deadline) → fallback; a saturated bulkhead makes readiness DEGRADED |
| `fallback-circuitbreaker.test.js` | fallback over retry → circuit breaker; the open breaker is a DEGRADED health component |
| `order-flow-data-patterns.test.js` | database per service → event sourcing → dead letter queue → idempotent consumer → CQRS view, with a duplicate and a poison message |
| `outbox-dead-letter-queue.test.js` | outbox relay → work queue with DLQ → idempotent consumer, with a lost acknowledgement and a blocked customer |
| `bff-discovery-composition.test.js` | gateway → mobile BFF → service discovery → API composition, `order.viewed` through pub/sub; one request over real HTTP on `127.0.0.1` |
| `release-pipeline.test.js` | strangler fig → sidecar → feature flag → canary (automatic rollback, then 1..100 %) → blue/green cut-over and rollback |
| `strangler-gateway-breaker.test.js` | API gateway → strangler router → circuit breaker: 503 while open, rollback to legacy, re-migrate |
| `observability-stack.test.js` | correlation id + tracing + log aggregation across gateway → orders → payments |
| `saga-observability.test.js` | saga steps and compensations traced and logged with one correlation id |

### Regression tests

Every case in `../fixtures/regression/*.json` (all 42 design-pattern fixtures,
one `tests/regression/<name>.test.js` file each) must produce exactly what
`../../tools/generate_fixtures.py` and its `tools/reference/` modules produce.
`named-bugs.test.js` holds tests named after bugs that are easy to bring back,
such as "plain startsWith routed /usersx to the /users service" or "caching
proxy cached a rejected promise". The newer groups keep their named bugs in
`named-bugs-gof2.test.js`, `named-bugs-gof3.test.js`,
`resilience-named-bugs.test.js`, `microservices-data-bugs.test.js`,
`named-bugs-communication.test.js`, `deployment-bugs.test.js` and
`observability-bugs.test.js`; the abstractfactory, bridge, composite and
flyweight fixture files also hold those patterns' named bugs (`bug: ...`).

## Node.js-specific notes

- **Test locations.** `node:test` has no convention like Go's `_test.go`, so
  tests live under `tests/unit`, `tests/integration` and `tests/regression`
  (the layout CONTRIBUTING.md asks for). They import the code by relative path.
- **Globs, not directories.** Node 22's `node --test tests/unit/` does not
  accept a bare directory, so the Makefile passes a quoted glob
  (`"tests/unit/*.test.js"`) that Node expands itself (same on every shell).
- **Single thread.** JavaScript code runs on one thread per realm, so the
  singleton needs no lock. Concurrency still exists *between* `await`s: see the
  caching proxy (request coalescing) and the half-open circuit breaker (only
  one trial in flight).
- **Async where real systems are async.** Proxies, the gateway, the breaker,
  retry, saga, outbox relay, bulkhead `execute`, the time limiter / deadline,
  the fallback chain, the health checker and the API composer
  (`Promise.allSettled`) return promises; in-memory parts (event bus,
  state machine, editor) stay synchronous.
- **Errors.** Every failure is a named `Error` subclass (`UnknownChannelError`,
  `InvalidTransitionError`, `CircuitOpenError`, ...) so callers can use
  `instanceof`; wrappers keep the original error in `cause`.
- **Determinism.** Clocks (`now`), sleepers (`sleep`), id generators and
  failures are injected, so no test waits on real time.
- **Money** is integer cents and **time** is integer milliseconds, as in the
  fixtures.
- **Loopback HTTP.** The HTTP test uses `http.request` against `127.0.0.1`
  on a port chosen by the OS (`listen(0)`), so proxy environment variables
  and port clashes cannot affect it.

## Topics

| Group | Pattern | Code | Lesson |
|---|---|---|---|
| Creational | Singleton | [app-config.js](creational/singleton/app-config.js) | [README](creational/singleton/README.md) |
| Creational | Factory Method | [notification-factory.js](creational/factorymethod/notification-factory.js) | [README](creational/factorymethod/README.md) |
| Creational | Abstract Factory | [widget-factory.js](creational/abstractfactory/widget-factory.js) | [README](creational/abstractfactory/README.md) |
| Creational | Builder | [http-request-builder.js](creational/builder/http-request-builder.js) | [README](creational/builder/README.md) |
| Creational | Prototype | [document-prototype.js](creational/prototype/document-prototype.js) | [README](creational/prototype/README.md) |
| Structural | Adapter | [temperature-adapter.js](structural/adapter/temperature-adapter.js) | [README](structural/adapter/README.md) |
| Structural | Decorator | [coffee.js](structural/decorator/coffee.js) | [README](structural/decorator/README.md) |
| Structural | Facade | [order-facade.js](structural/facade/order-facade.js) | [README](structural/facade/README.md) |
| Structural | Proxy | [data-proxy.js](structural/proxy/data-proxy.js) | [README](structural/proxy/README.md) |
| Structural | Bridge | [remote.js](structural/bridge/remote.js) | [README](structural/bridge/README.md) |
| Structural | Composite | [file-system.js](structural/composite/file-system.js) | [README](structural/composite/README.md) |
| Structural | Flyweight | [forest.js](structural/flyweight/forest.js) | [README](structural/flyweight/README.md) |
| Behavioral | Strategy | [pricing-strategy.js](behavioral/strategy/pricing-strategy.js) | [README](behavioral/strategy/README.md) |
| Behavioral | Observer | [event-bus.js](behavioral/observer/event-bus.js) | [README](behavioral/observer/README.md) |
| Behavioral | Command | [text-editor.js](behavioral/command/text-editor.js) | [README](behavioral/command/README.md) |
| Behavioral | State | [order-state.js](behavioral/state/order-state.js) | [README](behavioral/state/README.md) |
| Behavioral | Chain of Responsibility | [approval-chain.js](behavioral/chainofresponsibility/approval-chain.js) | [README](behavioral/chainofresponsibility/README.md) |
| Behavioral | Iterator | [playlist.js](behavioral/iterator/playlist.js) | [README](behavioral/iterator/README.md) |
| Behavioral | Mediator | [chat-room.js](behavioral/mediator/chat-room.js) | [README](behavioral/mediator/README.md) |
| Behavioral | Memento | [editor-memento.js](behavioral/memento/editor-memento.js) | [README](behavioral/memento/README.md) |
| Behavioral | Template Method | [data-exporter.js](behavioral/templatemethod/data-exporter.js) | [README](behavioral/templatemethod/README.md) |
| Behavioral | Visitor | [shopping-cart.js](behavioral/visitor/shopping-cart.js) | [README](behavioral/visitor/README.md) |
| Behavioral | Interpreter | [expression.js](behavioral/interpreter/expression.js) | [README](behavioral/interpreter/README.md) |
| Microservices | API Gateway | [api-gateway.js](microservices/apigateway/api-gateway.js) | [README](microservices/apigateway/README.md) |
| Microservices | Service Discovery | [service-discovery.js](microservices/servicediscovery/service-discovery.js) | [README](microservices/servicediscovery/README.md) |
| Microservices | API Composition | [api-composition.js](microservices/apicomposition/api-composition.js) | [README](microservices/apicomposition/README.md) |
| Microservices | Backend for Frontend | [backend-for-frontend.js](microservices/backendforfrontend/backend-for-frontend.js) | [README](microservices/backendforfrontend/README.md) |
| Microservices | Publish-Subscribe | [pubsub.js](microservices/pubsub/pubsub.js) | [README](microservices/pubsub/README.md) |
| Microservices | Circuit Breaker | [circuit-breaker.js](microservices/circuitbreaker/circuit-breaker.js) | [README](microservices/circuitbreaker/README.md) |
| Microservices | Retry | [retry.js](microservices/retry/retry.js) | [README](microservices/retry/README.md) |
| Microservices | Bulkhead | [bulkhead.js](microservices/bulkhead/bulkhead.js) | [README](microservices/bulkhead/README.md) |
| Microservices | Rate Limiter | [rate-limiter.js](microservices/ratelimiter/rate-limiter.js) | [README](microservices/ratelimiter/README.md) |
| Microservices | Timeout | [timeout.js](microservices/timeout/timeout.js) | [README](microservices/timeout/README.md) |
| Microservices | Fallback | [fallback.js](microservices/fallback/fallback.js) | [README](microservices/fallback/README.md) |
| Microservices | Health Check | [health-check.js](microservices/healthcheck/health-check.js) | [README](microservices/healthcheck/README.md) |
| Microservices | Saga | [saga.js](microservices/saga/saga.js) | [README](microservices/saga/README.md) |
| Microservices | Transactional Outbox | [outbox.js](microservices/outbox/outbox.js) | [README](microservices/outbox/README.md) |
| Microservices | Database per Service | [database-per-service.js](microservices/databaseperservice/database-per-service.js) | [README](microservices/databaseperservice/README.md) |
| Microservices | CQRS | [cqrs.js](microservices/cqrs/cqrs.js) | [README](microservices/cqrs/README.md) |
| Microservices | Event Sourcing | [event-sourcing.js](microservices/eventsourcing/event-sourcing.js) | [README](microservices/eventsourcing/README.md) |
| Microservices | Idempotent Consumer | [idempotent-consumer.js](microservices/idempotentconsumer/idempotent-consumer.js) | [README](microservices/idempotentconsumer/README.md) |
| Microservices | Dead Letter Queue | [dead-letter-queue.js](microservices/deadletterqueue/dead-letter-queue.js) | [README](microservices/deadletterqueue/README.md) |
| Microservices | Sidecar | [sidecar.js](microservices/sidecar/sidecar.js) | [README](microservices/sidecar/README.md) |
| Microservices | Strangler Fig | [strangler-router.js](microservices/stranglerfig/strangler-router.js) | [README](microservices/stranglerfig/README.md) |
| Microservices | Blue/Green Deployment | [blue-green.js](microservices/bluegreen/blue-green.js) | [README](microservices/bluegreen/README.md) |
| Microservices | Canary Release | [canary-release.js](microservices/canary/canary-release.js) | [README](microservices/canary/README.md) |
| Microservices | Feature Flags | [feature-flags.js](microservices/featureflags/feature-flags.js) | [README](microservices/featureflags/README.md) |
| Microservices | Distributed Tracing | [distributed-tracing.js](microservices/distributedtracing/distributed-tracing.js) | [README](microservices/distributedtracing/README.md) |
| Microservices | Log Aggregation | [log-aggregation.js](microservices/logaggregation/log-aggregation.js) | [README](microservices/logaggregation/README.md) |
| Microservices | Correlation ID | [correlation-id.js](microservices/correlationid/correlation-id.js) | [README](microservices/correlationid/README.md) |
