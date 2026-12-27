# Singleton (Rust)

**Concept.** Exactly one instance of a type for the whole process, created
lazily on first use and reachable from anywhere. Here: `AppConfig`, the
application's settings.

**When to use.** Things that are truly process-wide and stateless or
append-only: a logger, a metrics registry, a connection pool configured once.
Prefer passing a value (`&AppConfig` or `Arc<AppConfig>`) from `main` in
almost every other case.

## Trade-offs

| Pro | Con |
|---|---|
| One shared instance, no plumbing through every function | Hidden dependency: signatures do not say "reads global config" |
| Lazy: nothing is built until first use | Global mutable state leaks between tests |
| Thread-safe creation (exactly one instance even under a race) | Tests that touch it must run one at a time (see the `SERIAL` lock in the unit tests) |

**Why singletons hurt testability.** Every test shares the same instance, so
a test that calls `set("log.level", "debug")` changes what the next test
sees, and parallel tests race. The module exposes a documented
`AppConfig::reset_for_tests()` and its tests take a lock, which is the cost
you pay for global state.

**Rust notes.** The global is `static INSTANCE: Mutex<Option<Arc<AppConfig>>>`.
`std::sync::OnceLock` is the idiomatic lazy global, but in a `static` it can never
be emptied (`take` needs `&mut`), which would make the test-only reset impossible. Poisoned locks are recovered
with `PoisonError::into_inner` instead of panicking.

## API

| Item | Meaning |
|---|---|
| `AppConfig::global() -> Arc<AppConfig>` | the shared instance (created on first call) |
| `get(&self, key) -> Option<String>` / `set(&self, key, value)` | read / change a setting |
| `entries(&self)` | all settings, sorted |
| `AppConfig::creation_count()` | how many times the constructor ran |
| `AppConfig::reset_for_tests()` | **test only**: drop the instance |

## Usage

```rust
use designpatterns::creational::singleton::AppConfig;

let cfg = AppConfig::global();
assert_eq!(cfg.get("log.level").as_deref(), Some("info"));
assert!(std::sync::Arc::ptr_eq(&cfg, &AppConfig::global()));
```

## Common mistakes

* Check-then-create without a lock: two threads both see "none" and build two instances.
* Calling the reset from production code.
* Using a singleton for things that differ per request or per test (users, clocks, database handles).
* Forgetting that every test in the process shares it.

## How to run

Run this lesson's demo, which builds the pattern on a small example and
prints each step, from the Rust folder:

```bash
cd designpatterns/rust
cargo run --example creational_singleton
```

Rust can't put `main` in a library file, so the demo is
[`demo.rs`](demo.rs) next to the lesson, registered as an `[[example]]`
in `Cargo.toml`.
