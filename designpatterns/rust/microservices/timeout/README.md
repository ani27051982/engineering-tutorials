# Timeout and deadline propagation (Rust)

**What it is.** Never wait longer than you can afford. A product page has
1000 ms to answer and calls `pricing`, `inventory` and `reviews` one after
another. A **per-call timeout** caps each call; a **deadline** caps the
whole request, and every downstream call gets only what is **left** of the
budget, so the request as a whole cannot overrun it.

Code: mod.rs (unit tests in its `#[cfg(test)] mod tests`).

## How it works

```text
budget 1000:  pricing    takes 600, gets 1000 -> ok       400 left
              inventory  needs 700, gets 400  -> timeout  0 left (clock at 1000)
              reviews    -                    -> skipped  (deadline exceeded, never called)
```

* **Time limiter:** runs one call with `timeout_ms >= 1` and measures the
  elapsed time; if the downstream answered but took **more** than its
  timeout, the late answer is discarded and a call-timeout error is raised
  instead. The limiter checks after the call and cannot stop it: a downstream
  that ignores its timeout still keeps the caller waiting. So give the timeout
  to the client that does the I/O.
  Finishing **exactly** at the timeout is in time.
* **Deadline:** `remaining = max(0, started_at + budget - now)`. A call with
  no budget left fails with a deadline-exceeded error **without** being
  made. Otherwise the downstream gets `min(remaining, per_call_timeout)`
  (just `remaining` without a per-call timeout). A timed-out call does not
  end the request by itself; the request stops once the budget is spent.
* **Simulated downstream:** an in-process stand-in for a network call that
  takes a known time on a manual clock. If that is longer than its timeout it
  moves the clock by the timeout only (the caller stopped waiting) and fails.

Everything runs on an injected clock; nothing sleeps. Behaviour matches
`fixtures/regression/timeout.json`.

## When to use it

* Every remote call. A call without a timeout is a call that can hang
  forever and take a thread, a connection and a user with it.
* Request paths that fan out to several services: propagate the deadline
  (gRPC deadlines, an `X-Request-Deadline` header, Go's `context`) so deep
  calls do not keep working for a caller that has already given up.

## Trade-offs

* **Pro:** bounded latency; freed resources (bulkhead slots, threads);
  failures surface quickly, so fallbacks and retries can act.
* **Con:** too tight and healthy-but-slow calls fail; too loose and the
  timeout protects nothing. Base timeouts on measured latency percentiles.
* A timed-out call may still complete on the server (a payment may go
  through). Pair timeouts on writes with idempotency keys.
* Retries must fit inside the deadline: three retries of a 1000 ms call do
  not fit in a 1000 ms budget.

## Public API

| Item | Meaning |
|---|---|
| downstream | any `FnOnce(u64) -> Result<T, TimeoutError>` |
| `SimulatedDownstream::new(clock, duration_ms, value)`, `.call(timeout_ms)` | takes `duration_ms` on a `ManualClock`, or the timeout and then `CallTimeout` |
| `TimeLimiter::new(clock).call(timeout_ms, downstream)` | `TimeoutError::CallTimeout { timeout_ms }` when late; `InvalidTimeout` for 0 |
| `Deadline::new(clock, budget_ms)`, `remaining_ms()`, `is_expired()` | the request budget (`u64`, so it cannot be negative) |
| `deadline.call(downstream, timeout_ms: Option<u64>)` | `TimeoutError::DeadlineExceeded` without calling when spent |
| `TimeoutError::Failed(String)` | any other downstream failure |

## Usage

```rust
use designpatterns::microservices::timeout::*;

let clock = ManualClock::new(0);
let deadline = Deadline::new(clock.clone(), 1000);
let pricing = SimulatedDownstream::new(clock.clone(), 600, "price");
deadline.call(|t| pricing.call(t), None)?;                     // 400 ms left
let inventory = SimulatedDownstream::new(clock.clone(), 700, "stock");
let stock = deadline.call(|t| inventory.call(t), Some(300));   // gets min(400, 300)
assert_eq!(stock, Err(TimeoutError::CallTimeout { timeout_ms: 300 }));
assert_eq!(deadline.remaining_ms(), 100);
```

## Common mistakes

* Giving every downstream call the full request budget, so three calls can
  take three budgets.
* Trusting the downstream to respect its timeout instead of measuring it
  (a late answer must be discarded).
* Making a call when the budget is already spent instead of failing fast.
* Treating "finished exactly at the timeout" as a timeout (off by one).
* Sleeping on the real clock in tests; inject the clock instead.

## How to run

Run this lesson's demo, which builds the pattern on a small example and
prints each step, from the Rust folder:

```bash
cd designpatterns/rust
cargo run --example microservices_timeout
```

Rust can't put `main` in a library file, so the demo is
[`demo.rs`](demo.rs) next to the lesson, registered as an `[[example]]`
in `Cargo.toml`.
