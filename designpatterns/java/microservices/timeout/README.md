# Timeout and deadline propagation (Java)

**What it is.** Never wait longer than you can afford. A product page has
1000 ms to answer and calls `pricing`, `inventory` and `reviews` one after
another. A **per-call timeout** caps each call; a **deadline** caps the
whole request, and every downstream call gets only what is **left** of the
budget, so the request as a whole cannot overrun it.

Code: TimeLimiter.java, Deadline.java, SimulatedDownstream.java, ManualClock.java, Downstream.java, CallTimeoutException.java, DeadlineExceededException.java.

## How to run

`TimeLimiter.java` has a `main` that runs this lesson on a small example and prints one line per step: a per-call time limiter lets a fast downstream answer and cuts a slow one off at its timeout, and a request deadline shares one budget across several calls so each call gets `min(remaining budget, its own timeout)`; once the budget is spent no call is made at all.
Run it from the language folder:

```bash
cd designpatterns/java
make run CLASS=microservices.timeout.TimeLimiter
# or without make:
mvn -q compile && java -cp target/classes microservices.timeout.TimeLimiter
```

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
| `interface Downstream<T> { T call(long timeoutMillis); }` | a call that must finish within its timeout |
| `new ManualClock(start)`, `getAsLong()`, `advance(ms)`, `set(ms)` | the simulation clock (a `LongSupplier`) |
| `new SimulatedDownstream<>(clock, durationMillis, value)` | takes `durationMillis`, or the timeout and then throws |
| `new TimeLimiter(clock).call(timeoutMillis, downstream)` | `CallTimeoutException` when late (answer discarded) |
| `new Deadline(clock, budgetMillis)`, `remainingMillis()`, `isExpired()` | the request budget |
| `deadline.call(downstream)`, `deadline.call(downstream, timeoutMillis)` | `DeadlineExceededException` without calling when spent |

Both exceptions are unchecked and carry `httpStatus()` (504) for a gateway.

## Usage

```java
ManualClock clock = new ManualClock(0);
Deadline deadline = new Deadline(clock, 1000);
String price = deadline.call(new SimulatedDownstream<>(clock, 600, "price"));      // 400 ms left
try {
    deadline.call(new SimulatedDownstream<>(clock, 700, "stock"), 300);           // gets min(400, 300)
} catch (CallTimeoutException e) {
    // serve without stock; 100 ms of budget are still left for reviews
}
```

## Common mistakes

* Giving every downstream call the full request budget, so three calls can
  take three budgets.
* Trusting the downstream to respect its timeout instead of measuring it
  (a late answer must be discarded).
* Making a call when the budget is already spent instead of failing fast.
* Treating "finished exactly at the timeout" as a timeout (off by one).
* Sleeping on the real clock in tests; inject the clock instead.
