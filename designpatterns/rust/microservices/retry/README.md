# Retry with exponential backoff (Rust)

**Concept.** Re-run an operation that failed for a transient reason, waiting
longer each time:

```
delay before retry i = min(base_delay * multiplier^i, max_delay)     (i = 0, 1, ...)
```

At most `max_attempts` runs; **no sleep after the last attempt**. Sleeping is
injected through the `Sleeper` trait so tests record delays instead of
waiting (`fixtures/regression/retry.json`). An optional jitter hook defaults to none.

**When to use.** Idempotent calls that fail transiently (timeouts, 503,
connection resets). Not for errors that will never succeed (404, validation,
"circuit open").

## Trade-offs

* Pro: rides out short blips without bothering the caller.
* Con: multiplies load on a struggling service; adds latency to failures.
  Jitter spreads retries of many clients; a circuit breaker stops retries
  entirely when the dependency is down.
* `checked_pow`/`checked_mul` turn overflow into "use the cap" rather than a panic or a wrapped tiny delay.

## API

| Item | Meaning |
|---|---|
| `RetryPolicy::new(max_attempts, base_delay_ms, multiplier, max_delay_ms)?` | `RetryConfigError` on 0 attempts / 0 multiplier |
| `.with_jitter(Fn(u64) -> u64)` | optional jitter hook |
| `delay_for(retry_index)` | the backoff schedule |
| `execute(&mut sleeper, FnMut(attempt) -> Result<T, E>)` | retry every error |
| `execute_if(&mut sleeper, is_retryable, op)` | stop at once on non-retryable errors |
| `RetryError { attempts, last_error }` | the final failure |
| `trait Sleeper`, `RecordingSleeper`, `ThreadSleeper`, any `FnMut(u64)` | injected waiting |

## Usage

```rust
use designpatterns::microservices::retry::*;

let policy = RetryPolicy::new(4, 100, 2, 300)?;
let mut sleeper = RecordingSleeper::new();
let result = policy.execute(&mut sleeper, |attempt| fetch_price(attempt));
// on three failures: sleeper.delays == [100, 200, 300]
```

## Common mistakes

* Capping each delay but not the total. Every attempt can also run into its own
  timeout, and the caller waits for all of them; give the whole operation a
  deadline too (`../timeout`).
* Sleeping after the final attempt.
* Retrying non-idempotent operations (double charges) or permanent errors.
* Unbounded exponent overflow on long retry chains.
* All clients retrying on the same schedule (add jitter in production).

## How to run

Run this lesson's demo, which builds the pattern on a small example and
prints each step, from the Rust folder:

```bash
cd designpatterns/rust
cargo run --example microservices_retry
```

Rust can't put `main` in a library file, so the demo is
[`demo.rs`](demo.rs) next to the lesson, registered as an `[[example]]`
in `Cargo.toml`.
