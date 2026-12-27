# Circuit Breaker (Rust)

**Concept.** Stop calling a dependency that keeps failing: callers fail fast,
and the dependency gets time to recover.

```
CLOSED --(failures >= threshold)--> OPEN --(reset timeout passed)--> HALF_OPEN
HALF_OPEN --trial succeeds--> CLOSED      HALF_OPEN --trial fails--> OPEN (timer restarts)
```

* CLOSED: calls go through; consecutive failures are counted, a success resets the count.
* OPEN: calls are rejected without running the operation.
* HALF_OPEN: one trial call runs; others are rejected until it finishes.

A call that started before the last state change no longer counts when it
finishes: a slow old success must not close an open breaker. A panic counts as
a failure.

Time is injected through the `Clock` trait (`ManualClock` in tests,
`SystemClock` in real code), matching `fixtures/regression/circuitbreaker.json`.

**When to use.** Remote calls that can hang or fail repeatedly (HTTP, DB,
queues), especially together with retries and timeouts.

## Trade-offs

* Pro: protects callers (no pile-up on timeouts) and the dependency (no retry storm).
* Con: thresholds and timeouts need tuning; a breaker per instance sees only
  its own traffic; during OPEN even requests that would succeed are rejected.
* Combine with retry carefully: do **not** retry `CircuitError::Open`
  (see the gateway integration test).

## API

| Item | Meaning |
|---|---|
| `CircuitBreaker::new(failure_threshold, reset_timeout_ms, clock)` | starts CLOSED |
| `call(FnOnce() -> Result<T, E>) -> Result<T, CircuitError<E>>` | run through the breaker |
| `CircuitError::{Open, Inner(E)}` | rejected vs. operation failed |
| `state()`, `consecutive_failures()` | inspection |
| `allow_request() -> Option<Permit>`, `record_success(permit)`, `record_failure(permit)` | `call` taken apart, for async code that cannot hold `&mut` during the operation; `None` = rejected |
| `trait Clock`, `ManualClock::{new, set, advance}`, `SystemClock` | injected time |

## Usage

```rust
use designpatterns::microservices::circuitbreaker::*;

let clock = ManualClock::new(0);
let mut breaker = CircuitBreaker::new(3, 1_000, clock.clone());
match breaker.call(|| call_inventory_service()) {
    Ok(stock) => println!("{stock}"),
    Err(CircuitError::Open) => println!("try later"),
    Err(CircuitError::Inner(e)) => println!("failed: {e}"),
}
```

## Common mistakes

* Counting answers that say nothing about the dependency's health. Every error
  counts here, so a burst of 404s or validation errors would open the breaker:
  handle those inside the operation passed to `call`.
* Not restarting the timer when a half-open trial fails.
* Counting total failures instead of consecutive ones (one bad minute a day trips it forever).
* Using wall-clock time, which can jump backwards; use a monotonic clock.
* Treating a rejected call as a failure of the dependency.
* Dropping a `Permit` without recording the outcome (a cancelled future, an
  early `?`): the trial then never ends and every later call is rejected.

## How to run

Run this lesson's demo, which builds the pattern on a small example and
prints each step, from the Rust folder:

```bash
cd designpatterns/rust
cargo run --example microservices_circuitbreaker
```

Rust can't put `main` in a library file, so the demo is
[`demo.rs`](demo.rs) next to the lesson, registered as an `[[example]]`
in `Cargo.toml`.
