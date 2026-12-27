# Design patterns in Rust

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/rust--designpatterns-rust.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/rust.yml)

Fifty patterns (twenty-three Gang-of-Four plus twenty-seven microservice
patterns), each a small, documented module with its own unit tests, plus
integration tests that wire several patterns together and regression tests
driven by the shared JSON fixtures in `../fixtures/regression/`. The same folders exist in the Java,
Python, Node.js, Go and R versions, so you can compare one lesson across
languages.

## Layout

```
designpatterns/rust/
├── Cargo.toml            crate "designpatterns", edition 2021, [lib] path = "lib.rs",
│                         one [[example]] per lesson demo
├── lib.rs                crate root: pub mod creational / structural / behavioral / microservices
├── Makefile              test-unit, test-integration, test-regression, test (+ lint, doc, run, run-all)
├── creational/
│   ├── mod.rs
│   ├── singleton/        mod.rs (code + #[cfg(test)] unit tests) + demo.rs (runnable demo) + README.md
│   ├── factorymethod/
│   ├── abstractfactory/
│   ├── builder/
│   └── prototype/
├── structural/           adapter/ decorator/ facade/ proxy/ bridge/ composite/ flyweight/
├── behavioral/           strategy/ observer/ command/ state/
│                         chainofresponsibility/ iterator/ mediator/ memento/
│                         templatemethod/ visitor/ interpreter/
├── microservices/        apigateway/ servicediscovery/ apicomposition/ backendforfrontend/ pubsub/
│                         circuitbreaker/ retry/ bulkhead/ ratelimiter/ timeout/ fallback/ healthcheck/
│                         saga/ outbox/ databaseperservice/ cqrs/ eventsourcing/ idempotentconsumer/ deadletterqueue/
│                         sidecar/ stranglerfig/ bluegreen/ canary/ featureflags/
│                         distributedtracing/ logaggregation/ correlationid/
└── tests/
    ├── integration/      main.rs + one file per scenario
    └── regression/       main.rs, fixtures.rs (JSON loader), fixture_cases.rs, named_bugs.rs,
                          plus <group>_fixtures.rs / <group>_bugs.rs for each newer group
```

## Prerequisites

* Rust stable (developed with 1.97; needs 1.82+ for `Option::is_none_or`), with `cargo`.
* `clippy` and `rustfmt` for `make lint` (optional).
* The only dependency is `serde_json`, a **dev-dependency** used to read the
  fixtures. The library itself uses only `std`.

## Running the lessons

Every lesson has a runnable demo that builds the pattern on a small example,
walks through its main operations, an edge case and an error path, and prints
one line per step. Rust can't put `main` in a library file, so each demo is a
`demo.rs` next to the lesson's `mod.rs`, registered in `Cargo.toml` as an
`[[example]]` named `<category>_<pattern>`. The demos are deterministic (time
and ids are injected) and need no network.

```sh
cargo run --example creational_singleton     # one lesson
make run EXAMPLE=microservices_circuitbreaker
make run-all                                 # build all examples once, run every demo, stop at the first failure
```

When you add a lesson, give it a `demo.rs` too and add its `[[example]]`
entry to `Cargo.toml` (`make run-all` runs every entry listed there).

## Running the tests

```sh
make test-unit          # cargo test --lib                 inline unit tests in every pattern
make test-integration   # cargo test --test integration    patterns working together
make test-regression    # cargo test --test regression     shared fixtures + named bug tests
make test               # all three
make lint               # cargo fmt --check && cargo clippy --all-targets -- -D warnings
make doc                # doc tests (the examples in /// comments) + rustdoc
```

Run one test by name: `cargo test --lib circuitbreaker` or
`cargo test --test regression half_open`.

## Rust-specific notes

* **Unit tests sit inside each file** (`#[cfg(test)] mod tests`), the Rust
  idiom: they can test private items and are compiled only for tests.
  Integration and regression tests live under `tests/`, where they can only
  use the public API, like any other crate would.
* **The library is at the folder root**, not in `src/`, so that
  `behavioral/strategy/mod.rs` sits at the same path as the other languages'
  `behavioral/strategy/`. `Cargo.toml` sets `[lib] path = "lib.rs"` and
  declares the two test targets explicitly.
* **Errors are values.** Fallible operations return `Result<_, SpecificError>`
  with a `Display` impl; library code does not panic on bad input. The one
  exception is the strategy lesson's `line_total`: a total that does not fit in
  a `u64` panics, because wrapping would charge a wrong amount.
* **Trait objects vs. generics.** Patterns that choose behaviour at run time
  (strategy, decorator, factory, state) use `Box<dyn Trait>`; wrappers fixed
  at compile time (proxies, the circuit breaker's clock) use generics.
* **Injected time.** `CircuitBreaker` takes a `Clock` and `RetryPolicy` takes a
  `Sleeper`, so tests use `ManualClock` / `RecordingSleeper` and never sleep.
  The rate limiter, timeout, health check, idempotent consumer, service
  discovery and pub/sub lessons reuse the circuit breaker's `Clock` /
  `ManualClock` instead of adding clocks of their own.
* **Ownership shapes some APIs.** The chat room holds `Weak<User>` and each
  user a clonable `ChatRoom` handle, so there is no `Rc` cycle; the dead letter
  queue, CQRS projector and outbox relay take the stores they work on per call;
  `ItemIterator::next_item` avoids a clash with `std::iter::Iterator` (use
  `into_std` to adapt). Each lesson's README explains where its Rust signature
  differs from the shared contract.
* **Shared mutable state** in tests uses `Rc<RefCell<..>>` / `Cell`; the
  library itself prefers `&mut self` so mutation is visible in signatures.
  The singleton is the exception (a global needs a `Mutex`).
* **No HTTP test for the gateway.** The standard library has no HTTP server
  and the crate has no runtime dependencies, so the gateway (and the BFF
  scenario) is tested in-process only (the spec asks for HTTP tests in Java,
  Python, Node.js and Go).
* Fixture files are read from `CARGO_MANIFEST_DIR/../fixtures/regression/`, so
  the tests work from any working directory.

## Topics

| Area | Pattern | Code | Lesson | Fixture |
|---|---|---|---|---|
| creational | Singleton | [mod.rs](creational/singleton/mod.rs) | [README](creational/singleton/README.md) | |
| creational | Factory Method | [mod.rs](creational/factorymethod/mod.rs) | [README](creational/factorymethod/README.md) | |
| creational | Abstract Factory | [mod.rs](creational/abstractfactory/mod.rs) | [README](creational/abstractfactory/README.md) | abstractfactory.json |
| creational | Builder | [mod.rs](creational/builder/mod.rs) | [README](creational/builder/README.md) | |
| creational | Prototype | [mod.rs](creational/prototype/mod.rs) | [README](creational/prototype/README.md) | |
| structural | Adapter | [mod.rs](structural/adapter/mod.rs) | [README](structural/adapter/README.md) | |
| structural | Decorator | [mod.rs](structural/decorator/mod.rs) | [README](structural/decorator/README.md) | decorator.json |
| structural | Facade | [mod.rs](structural/facade/mod.rs) | [README](structural/facade/README.md) | |
| structural | Proxy | [mod.rs](structural/proxy/mod.rs) | [README](structural/proxy/README.md) | |
| structural | Bridge | [mod.rs](structural/bridge/mod.rs) | [README](structural/bridge/README.md) | bridge.json |
| structural | Composite | [mod.rs](structural/composite/mod.rs) | [README](structural/composite/README.md) | composite.json |
| structural | Flyweight | [mod.rs](structural/flyweight/mod.rs) | [README](structural/flyweight/README.md) | flyweight.json |
| behavioral | Strategy | [mod.rs](behavioral/strategy/mod.rs) | [README](behavioral/strategy/README.md) | strategy.json |
| behavioral | Observer | [mod.rs](behavioral/observer/mod.rs) | [README](behavioral/observer/README.md) | observer.json |
| behavioral | Command | [mod.rs](behavioral/command/mod.rs) | [README](behavioral/command/README.md) | command.json |
| behavioral | State | [mod.rs](behavioral/state/mod.rs) | [README](behavioral/state/README.md) | state.json |
| behavioral | Chain of Responsibility | [mod.rs](behavioral/chainofresponsibility/mod.rs) | [README](behavioral/chainofresponsibility/README.md) | chainofresponsibility.json |
| behavioral | Iterator | [mod.rs](behavioral/iterator/mod.rs) | [README](behavioral/iterator/README.md) | iterator.json |
| behavioral | Mediator | [mod.rs](behavioral/mediator/mod.rs) | [README](behavioral/mediator/README.md) | mediator.json |
| behavioral | Memento | [mod.rs](behavioral/memento/mod.rs) | [README](behavioral/memento/README.md) | memento.json |
| behavioral | Template Method | [mod.rs](behavioral/templatemethod/mod.rs) | [README](behavioral/templatemethod/README.md) | templatemethod.json |
| behavioral | Visitor | [mod.rs](behavioral/visitor/mod.rs) | [README](behavioral/visitor/README.md) | visitor.json |
| behavioral | Interpreter | [mod.rs](behavioral/interpreter/mod.rs) | [README](behavioral/interpreter/README.md) | interpreter.json |
| microservices | API Gateway | [mod.rs](microservices/apigateway/mod.rs) | [README](microservices/apigateway/README.md) | apigateway.json |
| microservices | Service Discovery | [mod.rs](microservices/servicediscovery/mod.rs) | [README](microservices/servicediscovery/README.md) | servicediscovery.json |
| microservices | API Composition | [mod.rs](microservices/apicomposition/mod.rs) | [README](microservices/apicomposition/README.md) | apicomposition.json |
| microservices | Backend for Frontend | [mod.rs](microservices/backendforfrontend/mod.rs) | [README](microservices/backendforfrontend/README.md) | backendforfrontend.json |
| microservices | Publish-Subscribe | [mod.rs](microservices/pubsub/mod.rs) | [README](microservices/pubsub/README.md) | pubsub.json |
| microservices | Circuit Breaker | [mod.rs](microservices/circuitbreaker/mod.rs) | [README](microservices/circuitbreaker/README.md) | circuitbreaker.json |
| microservices | Retry | [mod.rs](microservices/retry/mod.rs) | [README](microservices/retry/README.md) | retry.json |
| microservices | Bulkhead | [mod.rs](microservices/bulkhead/mod.rs) | [README](microservices/bulkhead/README.md) | bulkhead.json |
| microservices | Rate Limiter | [mod.rs](microservices/ratelimiter/mod.rs) | [README](microservices/ratelimiter/README.md) | ratelimiter.json |
| microservices | Timeout | [mod.rs](microservices/timeout/mod.rs) | [README](microservices/timeout/README.md) | timeout.json |
| microservices | Fallback | [mod.rs](microservices/fallback/mod.rs) | [README](microservices/fallback/README.md) | fallback.json |
| microservices | Health Check | [mod.rs](microservices/healthcheck/mod.rs) | [README](microservices/healthcheck/README.md) | healthcheck.json |
| microservices | Saga | [mod.rs](microservices/saga/mod.rs) | [README](microservices/saga/README.md) | saga.json |
| microservices | Outbox | [mod.rs](microservices/outbox/mod.rs) | [README](microservices/outbox/README.md) | |
| microservices | Database per Service | [mod.rs](microservices/databaseperservice/mod.rs) | [README](microservices/databaseperservice/README.md) | databaseperservice.json |
| microservices | CQRS | [mod.rs](microservices/cqrs/mod.rs) | [README](microservices/cqrs/README.md) | cqrs.json |
| microservices | Event Sourcing | [mod.rs](microservices/eventsourcing/mod.rs) | [README](microservices/eventsourcing/README.md) | eventsourcing.json |
| microservices | Idempotent Consumer | [mod.rs](microservices/idempotentconsumer/mod.rs) | [README](microservices/idempotentconsumer/README.md) | idempotentconsumer.json |
| microservices | Dead Letter Queue | [mod.rs](microservices/deadletterqueue/mod.rs) | [README](microservices/deadletterqueue/README.md) | deadletterqueue.json |
| microservices | Sidecar | [mod.rs](microservices/sidecar/mod.rs) | [README](microservices/sidecar/README.md) | sidecar.json |
| microservices | Strangler Fig | [mod.rs](microservices/stranglerfig/mod.rs) | [README](microservices/stranglerfig/README.md) | stranglerfig.json |
| microservices | Blue/Green | [mod.rs](microservices/bluegreen/mod.rs) | [README](microservices/bluegreen/README.md) | bluegreen.json |
| microservices | Canary | [mod.rs](microservices/canary/mod.rs) | [README](microservices/canary/README.md) | canary.json |
| microservices | Feature Flags | [mod.rs](microservices/featureflags/mod.rs) | [README](microservices/featureflags/README.md) | featureflags.json |
| microservices | Distributed Tracing | [mod.rs](microservices/distributedtracing/mod.rs) | [README](microservices/distributedtracing/README.md) | distributedtracing.json |
| microservices | Log Aggregation | [mod.rs](microservices/logaggregation/mod.rs) | [README](microservices/logaggregation/README.md) | logaggregation.json |
| microservices | Correlation ID | [mod.rs](microservices/correlationid/mod.rs) | [README](microservices/correlationid/README.md) | correlationid.json |

## Integration scenarios (`tests/integration/`)

| File | What it proves |
|---|---|
| `gateway_resilience.rs` | gateway → retry → circuit breaker → flaky backend: breaker opens, gateway answers 503 without touching the backend, a success after the reset timeout closes it |
| `saga_facade.rs` | a saga over the facade's subsystems; failed payment compensates and restores stock; saga and facade end in the same state |
| `outbox_observer.rs` | outbox relay → `EventBus` → idempotent consumer: each event processed once across repeated runs, lost acks and broker outages |
| `command_state.rs` | command objects with undo/redo driving the order state machine |
| `order_flow.rs` | decorator prices a drink, strategy prices the order, builder makes the payment request, factory picks the notifier |
| `themed_file_browser.rs` | composite tree rendered by abstract-factory widgets; an observer event switches the theme |
| `remote_events.rs` | bridge remotes publish device status on the observer event bus |
| `forest_map.rs` | flyweight forests share one `Rc<TreeFactory>`; exported as a composite file tree |
| `chain_iterator.rs` | the approval chain's handlers walked with `ForwardIterator` / `FilterIterator`; the filter picks the same approver |
| `chat_memento.rs` | a compose box: memento undo of a typo, send through the `ChatRoom`, rejected sends restore the draft |
| `memento_command.rs` | the command `History<R>` with `R = Editor`, running commands whose undo restores a snapshot |
| `cart_report_export.rs` | visitor tax and shipping per item exported as CSV and Markdown by the template-method exporters |
| `expression_rules.rs` | interpreter rules as a strategy `PricingStrategy` (variables checked at load), and shipping rules in a new visitor |
| `resilience_path.rs` | rate limiter → bulkhead → timeout (deadline) → fallback; a saturated bulkhead makes readiness DEGRADED |
| `fallback_breaker.rs` | fallback over retry → circuit breaker; the open breaker is a DEGRADED health component |
| `order_flow_data_patterns.rs` | database per service → event sourcing → dead letter queue → idempotent consumer → CQRS view: a duplicate is charged once, a poison order is dead-lettered and redriven after the product exists |
| `outbox_dead_letter_queue.rs` | outbox relay → work queue with DLQ → idempotent consumer: a lost ack is charged once, a blocked customer ends in the DLQ |
| `bff_discovery_composition.rs` | gateway → mobile BFF → service discovery → API composition, `order.viewed` through pub/sub (in process; the standard library has no HTTP server) |
| `release_pipeline.rs` | strangler fig → sidecar → feature flag → canary (automatic rollback, then 1..100 %) → blue/green cut-over and rollback, all shared through `Rc<RefCell<_>>` |
| `strangler_gateway_breaker.rs` | API gateway → strangler router → circuit breaker: 502, 503 while open, rollback to legacy, re-migrate closes the breaker |
| `observability_stack.rs` | correlation id + tracing + log aggregation across gateway → orders → payments; logs found by correlation id and trace id; trace tree matches the call graph |
| `saga_observability.rs` | saga steps and compensations as child spans and correlated log lines |

## Regression tests (`tests/regression/`)

All 42 shared fixture files are replayed, every case:

* `fixture_cases.rs`: one test per original fixture file (9), every case.
* `named_bugs.rs`: one test per easy-to-reintroduce bug, e.g.
  `gateway_prefix_must_not_match_inside_a_path_segment`,
  `half_open_failure_restarts_the_reset_timer`,
  `retry_backoff_does_not_overflow_on_many_attempts`,
  `delete_and_undo_are_utf8_safe`.
* Each newer group has a fixture file and a named-bug file of its own:

| Group | Fixtures | Named bugs |
|---|---|---|
| abstract factory, bridge, composite, flyweight | `gof1_fixtures.rs` | `gof1_bugs.rs` |
| chain of responsibility, iterator, mediator, memento | `gof2_fixtures.rs` | `gof2_named_bugs.rs`, e.g. `history_overflow_drops_the_oldest_not_the_newest`, `room_must_not_keep_users_alive` |
| template method, visitor, interpreter | `gof3_fixture_cases.rs` | `gof3_named_bugs.rs` |
| resilience (bulkhead ... healthcheck) | `resilience_fixtures.rs` | `resilience_bugs.rs`, e.g. `ratelimiter_clock_going_backwards_must_not_drain_or_double_refill` |
| data (databaseperservice ... deadletterqueue) | `microservices_data_fixtures.rs` | `microservices_data_bugs.rs`, e.g. `recording_the_id_before_the_effect_loses_the_effect_when_it_fails`, `redrive_must_reset_the_attempt_count` |
| communication (servicediscovery ... pubsub) | `communication_fixtures.rs` | `communication_bugs.rs`, e.g. `heartbeat_does_not_revive_an_expired_instance`, `wildcard_does_not_match_extra_segments` |
| deployment (sidecar ... featureflags) | `deployment_fixtures.rs` (plus the known FNV-1a hashes) | `deployment_bugs.rs`, e.g. `canary_hash_wraps_instead_of_overflowing`, `bluegreen_failed_health_check_does_not_leave_a_switch_in_progress` |
| observability (tracing, logs, correlation id) | `observability_fixtures.rs` | `observability_bugs.rs` |
