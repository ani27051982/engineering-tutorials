# Timeout and deadline propagation (R)

**What it is.** Never wait longer than you can afford. A product page has
1000 ms to answer and calls `pricing`, `inventory` and `reviews` one after
another. A **per-call timeout** caps each call; a **deadline** caps the
whole request, and every downstream call gets only what is **left** of the
budget, so the request as a whole cannot overrun it.

Code: timeout.R.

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

| Member | Meaning |
|---|---|
| downstream | any `function(timeout_ms)` returning a value |
| `ManualClock$new(start_ms)`: `$now()`, `$advance(ms)`, `$set(ms)` | the simulation clock; pass `clock$now` as a clock function |
| `SimulatedDownstream$new(clock, duration_ms, value)`: `$call(timeout_ms)`, `$as_function()` | takes `duration_ms`, or the timeout and then signals `call_timeout_error` |
| `TimeLimiter$new(clock)$call(timeout_ms, downstream)` | `call_timeout_error` (field `timeout_ms`) when late |
| `Deadline$new(clock, budget_ms)`: `$remaining_ms()`, `$is_expired()` | the request budget |
| `$call(downstream, timeout_ms = NULL)` | `deadline_exceeded_error` without calling when spent |

## Usage

```r
clock <- ManualClock$new()
deadline <- Deadline$new(clock$now, 1000)
deadline$call(SimulatedDownstream$new(clock, 600, "price")$as_function())   # 400 ms left
stock <- tryCatch(
  deadline$call(SimulatedDownstream$new(clock, 700, "stock")$as_function(), timeout_ms = 300),
  call_timeout_error = function(e) NULL
)
deadline$remaining_ms()   # 100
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

`timeout.R` ends with a demo that exercises this lesson and prints each step; it sits in
an `if (sys.nframe() == 0L)` block, so it runs only when the file is executed as a
script, never when `load_all.R` or the tests source it:

```bash
cd designpatterns/r
Rscript microservices/timeout/timeout.R
```
