# Retry with Exponential Backoff (R)

**What it is.** Re-run a failing call a few times, waiting longer before each attempt:

```
delay after failure k = min(base_delay_ms * multiplier^(k - 1), max_delay_ms)
```

and **no** delay after the final attempt. With `max_attempts = 4, base = 100,
multiplier = 2, max = 300` the delays are 100, 200, 300 (matches
`fixtures/regression/retry.json`).

**When to use it.** Transient failures: dropped connections, timeouts, 503s. Only for
idempotent operations, or ones protected by an idempotency key; retrying "charge card"
without one can charge twice.

## Trade-offs

| Pros | Cons |
|---|---|
| Hides short glitches from callers | Adds latency to real failures |
| Backoff avoids hammering a struggling service | Synchronised clients retry in waves (add jitter) |
| Configurable per call | Without a circuit breaker, retries amplify an outage |

Sleeping is an injected `sleep(ms)` and jitter an injected `jitter(delay_ms)` (default:
none), so tests are instant and deterministic. `retry_on(e)` decides which errors are
worth retrying; others are re-raised immediately.

## API

| Function | Purpose |
|---|---|
| `retry_policy(max_attempts, base_delay_ms, multiplier, max_delay_ms)` | Validated config (`retry_policy` S3 list) |
| `backoff_delay_ms(policy, failure_index)` | Delay after failure k (capped; safe when `multiplier^k` is `Inf`) |
| `with_retry(policy, fn, sleep, jitter, retry_on)` | Run with retries; exhaustion → `retry_exhausted_error` with `attempts`, `last_error`, `status` |

## Usage

```r
policy <- retry_policy(max_attempts = 4, base_delay_ms = 100, multiplier = 2, max_delay_ms = 300)
with_retry(policy, function() call_flaky_service(),
           jitter = function(d) runif(1, 0, d))   # "full jitter" in production
```

## Common mistakes

* Capping each delay but not the total. Every attempt can also run into its own
  timeout, and the caller waits for all of them; give the whole operation a
  deadline too (`../timeout`).
* Sleeping after the last attempt (wasted time before reporting failure).
* Retrying non-idempotent operations or non-retryable errors (validation errors, 4xx).
* No cap on the delay, or no jitter across many clients.

## How to run

`retry.R` ends with a demo that exercises this lesson and prints each step; it sits in
an `if (sys.nframe() == 0L)` block, so it runs only when the file is executed as a
script, never when `load_all.R` or the tests source it:

```bash
cd designpatterns/r
Rscript microservices/retry/retry.R
```
