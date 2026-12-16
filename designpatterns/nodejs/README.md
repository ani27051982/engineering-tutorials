# Design patterns in Node.js

Seventeen patterns (classic Gang of Four plus five microservices patterns),
each in its own folder with a commented implementation, a README and unit,
integration and regression tests. The same folders exist in every language of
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
│   ├── builder/          http-request-builder.js  validated, immutable HttpRequest
│   └── prototype/        document-prototype.js    deep clone + prototype registry
├── structural/
│   ├── adapter/          temperature-adapter.js   Fahrenheit sensor -> Celsius interface
│   ├── decorator/        coffee.js                coffee add-ons (decorator.json)
│   ├── facade/           order-facade.js          inventory + payment + shipping
│   └── proxy/            data-proxy.js            caching and access-control proxies
├── behavioral/
│   ├── strategy/         pricing-strategy.js      regular / percentage / bulk (strategy.json)
│   ├── observer/         event-bus.js             pub/sub bus (observer.json)
│   ├── command/          text-editor.js           undo / redo (command.json)
│   └── state/            order-state.js           order lifecycle (state.json)
├── microservices/
│   ├── apigateway/       api-gateway.js           routing, request ids, node:http server
│   ├── circuitbreaker/   circuit-breaker.js       CLOSED / OPEN / HALF_OPEN
│   ├── retry/            retry.js                 exponential backoff
│   ├── saga/             saga.js                  orchestrated saga with compensation
│   └── outbox/           outbox.js                transactional outbox + idempotent consumer
├── tests/
│   ├── helpers/fixtures.js       loads ../fixtures/regression/<name>.json
│   ├── unit/*.test.js            one file per pattern
│   ├── integration/*.test.js     patterns working together (incl. real HTTP)
│   └── regression/*.test.js      shared fixtures + named bug regressions
├── Makefile
├── package.json
└── README.md
```

Each topic folder holds one module plus a `README.md` (concept, when to use,
trade-offs, API, usage, common mistakes).

## Prerequisites

- Node.js 22 or newer (`node --version`). Nothing to install: no
  `npm install` step.
- GNU Make for the `make` targets (or use the `npm run` scripts).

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

### Regression tests

Every case in `../fixtures/regression/*.json` (all 9 design-pattern fixtures)
must produce exactly what `../../tools/generate_fixtures.py` produces.
`named-bugs.test.js` holds tests named after bugs that are easy to bring back,
such as "plain startsWith routed /usersx to the /users service" or "caching
proxy cached a rejected promise".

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
  retry, saga and outbox relay return promises; in-memory parts (event bus,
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
| Creational | Builder | [http-request-builder.js](creational/builder/http-request-builder.js) | [README](creational/builder/README.md) |
| Creational | Prototype | [document-prototype.js](creational/prototype/document-prototype.js) | [README](creational/prototype/README.md) |
| Structural | Adapter | [temperature-adapter.js](structural/adapter/temperature-adapter.js) | [README](structural/adapter/README.md) |
| Structural | Decorator | [coffee.js](structural/decorator/coffee.js) | [README](structural/decorator/README.md) |
| Structural | Facade | [order-facade.js](structural/facade/order-facade.js) | [README](structural/facade/README.md) |
| Structural | Proxy | [data-proxy.js](structural/proxy/data-proxy.js) | [README](structural/proxy/README.md) |
| Behavioral | Strategy | [pricing-strategy.js](behavioral/strategy/pricing-strategy.js) | [README](behavioral/strategy/README.md) |
| Behavioral | Observer | [event-bus.js](behavioral/observer/event-bus.js) | [README](behavioral/observer/README.md) |
| Behavioral | Command | [text-editor.js](behavioral/command/text-editor.js) | [README](behavioral/command/README.md) |
| Behavioral | State | [order-state.js](behavioral/state/order-state.js) | [README](behavioral/state/README.md) |
| Microservices | API Gateway | [api-gateway.js](microservices/apigateway/api-gateway.js) | [README](microservices/apigateway/README.md) |
| Microservices | Circuit Breaker | [circuit-breaker.js](microservices/circuitbreaker/circuit-breaker.js) | [README](microservices/circuitbreaker/README.md) |
| Microservices | Retry | [retry.js](microservices/retry/retry.js) | [README](microservices/retry/README.md) |
| Microservices | Saga | [saga.js](microservices/saga/saga.js) | [README](microservices/saga/README.md) |
| Microservices | Transactional Outbox | [outbox.js](microservices/outbox/outbox.js) | [README](microservices/outbox/README.md) |
