# Circuit Breaker (R)

**What it is.** A wrapper around calls to a dependency that stops calling it after
repeated failures, so callers fail fast and the dependency gets time to recover.

```
CLOSED --failures >= threshold--> OPEN --timeout elapsed, next call--> HALF_OPEN
  ^                                 ^                                    |
  +----------- trial succeeds ------+------------ trial fails -----------+
```

* **CLOSED**: calls pass; consecutive failures are counted; a success resets the count.
* **OPEN**: calls are rejected with `circuit_open_error` (`status = 503L`) without calling.
* **HALF_OPEN**: the first call after `reset_timeout_ms` is a trial. Success → CLOSED;
  failure → OPEN with a fresh timeout.

Matches `fixtures/regression/circuitbreaker.json`. The OPEN → HALF_OPEN move happens
lazily on the next `call()`, so `state()` reports OPEN until someone calls.

**When to use it.** Remote calls that can hang or fail in bursts, especially behind a
retry policy (retries without a breaker amplify an outage).

## Trade-offs

| Pros | Cons |
|---|---|
| Fail fast instead of piling up timeouts | Rejects some calls that would have succeeded |
| Gives the dependency room to recover | Threshold and timeout need tuning |
| Clear 503 for callers | Per-process state: each instance trips on its own |

Time is an injected `clock()` (milliseconds), so tests never sleep.

## API

| Method | Purpose |
|---|---|
| `CircuitBreaker$new(failure_threshold, reset_timeout_ms, clock)` | Create (CLOSED) |
| `$call(fn)` | Run `fn()`; re-raises its error after recording it |
| `$state()`, `$failure_count()` | Inspect |

## Usage

```r
now <- 0
cb <- CircuitBreaker$new(3, 1000, clock = function() now)
result <- tryCatch(cb$call(function() fetch_price()),
                   circuit_open_error = function(e) "cached price")
```

## Common mistakes

* Counting answers that say nothing about the dependency's health. Every error
  counts here, so a burst of 404s or validation errors would open the breaker:
  handle those inside the operation passed to `call()`.
* Counting total failures instead of *consecutive* ones.
* Keeping the old `opened_at` when a half-open trial fails (the breaker re-closes too soon).
* Using wall-clock `Sys.time()` inside the breaker, which makes tests slow and flaky.

## How to run

`circuitbreaker.R` ends with a demo that exercises this lesson and prints each step; it
sits in an `if (sys.nframe() == 0L)` block, so it runs only when the file is executed as
a script, never when `load_all.R` or the tests source it:

```bash
cd designpatterns/r
Rscript microservices/circuitbreaker/circuitbreaker.R
```
