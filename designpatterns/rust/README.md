# Design patterns in Rust

Seventeen patterns (Gang-of-Four plus microservice patterns), each a small,
documented module with its own unit tests, plus integration tests that wire
several patterns together and regression tests driven by the shared JSON
fixtures in `../fixtures/regression/`. The same folders exist in the Java,
Python, Node.js, Go and R versions, so you can compare one lesson across
languages.

## Layout

```
designpatterns/rust/
├── Cargo.toml            crate "designpatterns", edition 2021, [lib] path = "lib.rs"
├── lib.rs                crate root: pub mod creational / structural / behavioral / microservices
├── Makefile              test-unit, test-integration, test-regression, test (+ lint, doc)
├── creational/
│   ├── mod.rs
│   ├── singleton/        mod.rs (code + #[cfg(test)] unit tests) + README.md
│   ├── factorymethod/
│   ├── builder/
│   └── prototype/
├── structural/           adapter/ decorator/ facade/ proxy/
├── behavioral/           strategy/ observer/ command/ state/
├── microservices/        apigateway/ circuitbreaker/ retry/ saga/ outbox/
└── tests/
    ├── integration/      main.rs + one file per scenario
    └── regression/       main.rs, fixtures.rs (JSON loader), fixture_cases.rs, named_bugs.rs
```

## Prerequisites

* Rust stable (developed with 1.97; needs 1.82+ for `Option::is_none_or`), with `cargo`.
* `clippy` and `rustfmt` for `make lint` (optional).
* The only dependency is `serde_json`, a **dev-dependency** used to read the
  fixtures. The library itself uses only `std`.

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
  with a `Display` impl; library code does not panic on bad input.
* **Trait objects vs. generics.** Patterns that choose behaviour at run time
  (strategy, decorator, factory, state) use `Box<dyn Trait>`; wrappers fixed
  at compile time (proxies, the circuit breaker's clock) use generics.
* **Injected time.** `CircuitBreaker` takes a `Clock` and `RetryPolicy` takes a
  `Sleeper`, so tests use `ManualClock` / `RecordingSleeper` and never sleep.
* **Shared mutable state** in tests uses `Rc<RefCell<..>>` / `Cell`; the
  library itself prefers `&mut self` so mutation is visible in signatures.
  The singleton is the exception (a global needs a `Mutex`).
* **No HTTP test for the gateway.** The standard library has no HTTP server
  and the crate has no runtime dependencies, so the gateway is tested
  in-process only (the spec asks for HTTP tests in Java, Python, Node.js and Go).
* Fixture files are read from `CARGO_MANIFEST_DIR/../fixtures/regression/`, so
  the tests work from any working directory.

## Topics

| Area | Pattern | Code | Lesson | Fixture |
|---|---|---|---|---|
| creational | Singleton | [mod.rs](creational/singleton/mod.rs) | [README](creational/singleton/README.md) | |
| creational | Factory Method | [mod.rs](creational/factorymethod/mod.rs) | [README](creational/factorymethod/README.md) | |
| creational | Builder | [mod.rs](creational/builder/mod.rs) | [README](creational/builder/README.md) | |
| creational | Prototype | [mod.rs](creational/prototype/mod.rs) | [README](creational/prototype/README.md) | |
| structural | Adapter | [mod.rs](structural/adapter/mod.rs) | [README](structural/adapter/README.md) | |
| structural | Decorator | [mod.rs](structural/decorator/mod.rs) | [README](structural/decorator/README.md) | decorator.json |
| structural | Facade | [mod.rs](structural/facade/mod.rs) | [README](structural/facade/README.md) | |
| structural | Proxy | [mod.rs](structural/proxy/mod.rs) | [README](structural/proxy/README.md) | |
| behavioral | Strategy | [mod.rs](behavioral/strategy/mod.rs) | [README](behavioral/strategy/README.md) | strategy.json |
| behavioral | Observer | [mod.rs](behavioral/observer/mod.rs) | [README](behavioral/observer/README.md) | observer.json |
| behavioral | Command | [mod.rs](behavioral/command/mod.rs) | [README](behavioral/command/README.md) | command.json |
| behavioral | State | [mod.rs](behavioral/state/mod.rs) | [README](behavioral/state/README.md) | state.json |
| microservices | API Gateway | [mod.rs](microservices/apigateway/mod.rs) | [README](microservices/apigateway/README.md) | apigateway.json |
| microservices | Circuit Breaker | [mod.rs](microservices/circuitbreaker/mod.rs) | [README](microservices/circuitbreaker/README.md) | circuitbreaker.json |
| microservices | Retry | [mod.rs](microservices/retry/mod.rs) | [README](microservices/retry/README.md) | retry.json |
| microservices | Saga | [mod.rs](microservices/saga/mod.rs) | [README](microservices/saga/README.md) | saga.json |
| microservices | Outbox | [mod.rs](microservices/outbox/mod.rs) | [README](microservices/outbox/README.md) | |

## Integration scenarios (`tests/integration/`)

| File | What it proves |
|---|---|
| `gateway_resilience.rs` | gateway → retry → circuit breaker → flaky backend: breaker opens, gateway answers 503 without touching the backend, a success after the reset timeout closes it |
| `saga_facade.rs` | a saga over the facade's subsystems; failed payment compensates and restores stock; saga and facade end in the same state |
| `outbox_observer.rs` | outbox relay → `EventBus` → idempotent consumer: each event processed once across repeated runs, lost acks and broker outages |
| `command_state.rs` | command objects with undo/redo driving the order state machine |
| `order_flow.rs` | decorator prices a drink, strategy prices the order, builder makes the payment request, factory picks the notifier |

## Regression tests (`tests/regression/`)

* `fixture_cases.rs`: one test per fixture file (all 9), every case.
* `named_bugs.rs`: one test per easy-to-reintroduce bug, e.g.
  `gateway_prefix_must_not_match_inside_a_path_segment`,
  `half_open_failure_restarts_the_reset_timer`,
  `retry_backoff_does_not_overflow_on_many_attempts`,
  `delete_and_undo_are_utf8_safe`.
