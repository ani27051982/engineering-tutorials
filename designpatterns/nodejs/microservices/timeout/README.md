# Timeout and deadline propagation (Node.js)

**What it is.** Never wait longer than you can afford. A product page has
1000 ms to answer and calls `pricing`, `inventory` and `reviews` one after
another. A **per-call timeout** caps each call; a **deadline** caps the
whole request, and every downstream call gets only what is **left** of the
budget, so the request as a whole cannot overrun it.

Code: timeout.js.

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
| downstream | any `(timeoutMs) => value` (sync or async) |
| `new ManualClock(startMs)`: `now()`, `advance(ms)`, `set(ms)` | the simulation clock |
| `new SimulatedDownstream(clock, durationMs, value)`: `call(timeoutMs)` | takes `durationMs`, or the timeout and then throws |
| `await new TimeLimiter(now).call(timeoutMs, downstream)` | `CallTimeoutError` when late (answer discarded) |
| `new Deadline(now, budgetMs)`: `remainingMs()`, `isExpired()` | the request budget |
| `await deadline.call(downstream, timeoutMs?)` | `DeadlineExceededError` without calling when spent |

Both errors carry `statusCode = 504` for a gateway.

## Usage

```js
import { CallTimeoutError, Deadline, ManualClock, SimulatedDownstream } from './timeout.js';

const clock = new ManualClock();
const now = () => clock.now();
const deadline = new Deadline(now, 1000);
const pricing = new SimulatedDownstream(clock, 600, 'price');
await deadline.call((t) => pricing.call(t));             // 400 ms left
const inventory = new SimulatedDownstream(clock, 700, 'stock');
await deadline.call((t) => inventory.call(t), 300)       // gets min(400, 300)
  .catch((e) => { if (!(e instanceof CallTimeoutError)) throw e; });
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

`timeout.js` ends with a `main()` that demonstrates the pattern step by step;
run the file directly from the language folder (importing it does not run the
demo):

```bash
cd designpatterns/nodejs
node microservices/timeout/timeout.js
```
