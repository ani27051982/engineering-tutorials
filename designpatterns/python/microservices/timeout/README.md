# Timeout and deadline propagation (Python)

**What it is.** Never wait longer than you can afford. A product page has
1000 ms to answer and calls `pricing`, `inventory` and `reviews` one after
another. A **per-call timeout** caps each call; a **deadline** caps the
whole request, and every downstream call gets only what is **left** of the
budget, so the request as a whole cannot overrun it.

Code: timeout.py.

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
| `Downstream` | any callable `downstream(timeout_ms) -> value` |
| `SimulatedDownstream(clock, duration_ms, value)` | callable; `clock` needs `__call__()` and `advance(ms)` (e.g. `tests.helpers.FakeClock`) |
| `TimeLimiter(clock).call(timeout_ms, downstream)` | `CallTimeoutError` when late (answer discarded); `ValueError` for `timeout_ms < 1` |
| `Deadline(clock, budget_ms)`: `remaining_ms()`, `is_expired()` | the request budget; `ValueError` for a negative budget |
| `Deadline.call(downstream, timeout_ms=None)` | `DeadlineExceededError` without calling when spent |

Both errors subclass the built-in `TimeoutError`.

## Usage

```python
from microservices.timeout import CallTimeoutError, Deadline, SimulatedDownstream
from tests.helpers import FakeClock

clock = FakeClock()
deadline = Deadline(clock, budget_ms=1000)
deadline.call(SimulatedDownstream(clock, 600, "price"))            # 400 ms left
try:
    deadline.call(SimulatedDownstream(clock, 700, "stock"), timeout_ms=300)
except CallTimeoutError:
    pass                                                            # 100 ms left for reviews
assert deadline.remaining_ms() == 100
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

The `main()` at the end of [timeout.py](timeout.py) is a runnable demo
(per-call timeouts and a request deadline shared by several calls, on simulated
time); run it from the language folder:

```bash
cd designpatterns/python
python3 -m microservices.timeout.timeout
```
