# Contract: microservices resilience patterns

Group `microservices_resilience`: five lessons in category `microservices`,
implemented in all six languages under `designpatterns/<lang>/microservices/<pattern>/`:
`bulkhead`, `ratelimiter`, `timeout`, `fallback`, `healthcheck`.

The reference implementation is `tools/reference/designpatterns_microservices_resilience.py`;
`python3 tools/generate_fixtures.py` writes `designpatterns/fixtures/regression/<pattern>.json`.
When this file and a generated fixture disagree, the fixture wins.

Shared rules, as for `circuitbreaker` and `retry`:

* Everything is in-process, single-threaded where possible and deterministic. Time
  comes from an injected clock that returns integer milliseconds (Go: `func() time.Time`
  and `time.Duration`, as the existing Go lessons do). Nothing sleeps.
* Integers only: time in ms, tokens in milli-tokens.
* Fixture encoding: `null` = returns nothing, `"error"` = must fail (exception, `Err`,
  error value, `stop()`).
* Names below are given in Python spelling; use each language's own casing
  (`try_acquire` → `tryAcquire` in Java/Node, `TryAcquire` in Go, `try_acquire` in Rust/R).

---

## 1. `bulkhead`

**Scenario.** An order service calls two downstreams, `payments` and `catalog`. Each
gets its own bulkhead (its own pool of concurrent-call slots and its own waiting queue),
so a slow `payments` dependency that holds all of its slots cannot take any of
`catalog`'s.

**Concepts and names.**

| Concept | Name |
|---|---|
| One isolated pool | `Bulkhead(name, max_concurrent, max_queue)` |
| Outcome of `acquire` | `Admission` with values `active`, `queued`, `rejected` (lower case strings) |
| Error when the call wrapper finds no free slot | `BulkheadFullError` (Java `BulkheadFullException`, Go `ErrBulkheadFull`, Rust `BulkheadError::Full`, R condition class `bulkhead_full_error`) |
| One bulkhead per downstream | `BulkheadRegistry` with `register(name, max_concurrent, max_queue)`, `get(name)`, `names()` (sorted) |

**Operations on `Bulkhead`.**

* `acquire(call_id) -> Admission`: a free slot makes the call `active`; otherwise, if
  fewer than `max_queue` calls are waiting, it is appended to the FIFO queue (`queued`);
  otherwise it is `rejected` and the rejected counter goes up. Rejection is a normal
  result, not an error.
* `release(call_id) -> promoted call id | none`: frees the slot of an **active** call. If
  calls are waiting, the **oldest** queued call takes the slot at once and its id is
  returned; otherwise nothing is returned.
* `execute(fn)`: the call wrapper for synchronous code. If a slot is free it runs `fn`
  in that slot and always releases it afterwards (also when `fn` fails), returning `fn`'s
  result. If no slot is free it raises `BulkheadFullError` and counts a rejection: a
  synchronous caller cannot wait in the queue, so the wrapper never queues. The ids it
  uses internally never clash with caller ids.
* Counters: `active_count`, `queued_count`, `rejected_count`; `is_saturated` is true when
  every slot is taken (`active_count == max_concurrent`).

**Invariant.** The queue is only non-empty while every slot is taken, so a new call can
never overtake a waiting one.

**Errors.** `max_concurrent < 1` or `max_queue < 0`; `acquire` with an id that is already
active or queued; `release` of an id that is not active (unknown or only queued);
registering a name twice; `get` of an unknown name.

**Fixture `bulkhead.json`.** `cases[]` of `{name, ops, expected}`. Ops run against one
fresh `BulkheadRegistry`; every op names a bulkhead:
`["register", name, max_concurrent, max_queue]` → `null`,
`["acquire", name, id]` → `"active" | "queued" | "rejected"`,
`["release", name, id]` → promoted id or `null`,
`["active", name]`, `["queued", name]`, `["rejected", name]` → integer,
`["saturated", name]` → boolean. Any op on an unknown name is `"error"`.

---

## 2. `ratelimiter`

**Scenario.** The edge of a public API limits each API key separately with a token
bucket. A partner key gets a higher limit through a per-key override.

**Concepts and names.** `RateLimiter(capacity, refill_per_second, clock)`;
`try_acquire(api_key) -> RateLimitDecision(allowed, retry_after_ms, remaining)`;
`set_override(api_key, capacity, refill_per_second)`.

**Rules (integer maths).**

* A bucket holds milli-tokens (1 token = 1000). Refilling `refill_per_second` tokens per
  second is exactly `refill_per_second` milli-tokens per millisecond, so no division is
  needed and no fraction is ever lost.
* A key's bucket is created **full** on its first `try_acquire` (or settled first by
  `set_override`, see below). Keys never share a bucket.
* Before every decision the bucket is refilled: `elapsed = now - last_refill`; if
  `elapsed > 0`, add `elapsed * refill_per_second`, cap at `capacity * 1000`, and set
  `last_refill = now`. A clock that goes backwards adds nothing and does not move
  `last_refill` back.
* At least 1000 milli-tokens: allowed, take 1000; `retry_after_ms = 0`;
  `remaining = milli_tokens // 1000` after taking.
* Otherwise rejected, nothing taken; `retry_after_ms = ceil((1000 - milli_tokens) /
  refill_per_second)` (rounded **up**, so a client that waits exactly that long succeeds);
  `remaining = 0`.
* `set_override(key, capacity, refill)`: from now on that key uses these limits. If the
  key already has a bucket, it is first refilled up to now at the **old** rate, then its
  milli-tokens are clamped to the new capacity (an override never adds tokens). A key
  without a bucket simply starts full at the new capacity.

**Errors.** `capacity < 1` or `refill_per_second < 1`, or either so large that the
milli-tokens would overflow the language's integer (constructor and override); an empty
API key (`try_acquire` and `set_override`).

**Fixture `ratelimiter.json`.** `cases[]` of `{name, args: {capacity, refill_per_second},
ops, expected}`. Each op carries the clock time first: `["try_acquire", t, key]` →
`{allowed, retry_after_ms, remaining}`; `["set_override", t, key, capacity, refill]` →
`null`. Set the injected clock to `t`, then call.

---

## 3. `timeout`

**Scenario.** A product page has 1000 ms to answer. It calls `pricing`, `inventory` and
`reviews` one after another; each call gets at most the time left in the request's
budget, optionally less through a per-call timeout.

**Concepts and names.**

| Concept | Name |
|---|---|
| A downstream call | any callable `downstream(timeout_ms) -> value` that must not take longer than `timeout_ms` |
| In-process stand-in for a network call | `SimulatedDownstream(clock, duration_ms, value)`: takes `duration_ms` on the fake clock; if that is more than `timeout_ms` it advances the clock by `timeout_ms` only (the caller stopped waiting) and raises `CallTimeoutError` |
| Per-call wrapper | `TimeLimiter(clock).call(timeout_ms, downstream)` |
| Request budget | `Deadline(clock, budget_ms)` with `remaining_ms()`, `is_expired()`, `call(downstream, timeout_ms=None)` |
| Errors | `CallTimeoutError` (the call did not finish in time), `DeadlineExceededError` (no budget left, the call was not made) |

Java uses `...Exception`, Go `ErrCallTimeout` / `ErrDeadlineExceeded`, Rust
`TimeoutError::CallTimeout` / `TimeoutError::DeadlineExceeded`, R condition classes
`call_timeout_error` / `deadline_exceeded_error`. A clock in the simulation is
advanceable (`advance(ms)`).

**Rules.**

* `TimeLimiter.call(timeout_ms, downstream)`: `timeout_ms` must be `>= 1`. It runs the
  downstream with that timeout and measures the elapsed time on the clock; if the
  downstream returns but took **more** than `timeout_ms`, the late answer is discarded and
  `CallTimeoutError` is raised. The limiter checks after the call and cannot stop it, so a
  downstream that ignores its timeout still keeps the caller waiting. Finishing **exactly**
  at the timeout is in time.
* `Deadline.remaining_ms() = max(0, started_at + budget_ms - now)`; expired when 0.
* `Deadline.call(downstream, timeout_ms=None)`: if no budget is left it raises
  `DeadlineExceededError` **without** calling. Otherwise the downstream gets
  `min(remaining, timeout_ms)` (just `remaining` without a per-call timeout) through
  `TimeLimiter`. A timed-out call does not end the request by itself; the request stops
  making calls once the budget is spent.

**Errors.** `budget_ms < 0`; a per-call or `TimeLimiter` timeout `< 1`; a negative
simulated duration.

**Fixture `timeout.json`.** `cases[]` of `{name, budget_ms, calls, expected}`. Each call
is `{service, duration_ms, timeout_ms?}` (no `timeout_ms` key = no per-call cap). Run the
calls in order on one `Deadline` started at time 0, each through a `SimulatedDownstream`.
`expected[i]` is `{result, timeout_ms, remaining_ms}`: `result` is `"ok"`, `"timeout"` or
`"skipped"` (`DeadlineExceededError`); `timeout_ms` is the timeout the call was given (0
when skipped); `remaining_ms` is the budget left afterwards.

---

## 4. `fallback`

**Scenario.** A recommendations service answers per user. When the recommendation engine
(primary) fails, it serves that user's last known good recommendations from a cache, and
when there are none it serves a static default (the bestsellers list).

**Concepts and names.** `FallbackChain(primary, default_supplier=None)` where
`primary(key) -> value` may fail and `default_supplier() -> value` may fail too;
`get(key) -> FallbackResult(value, source)`; `FallbackSource` with values `primary`,
`cache`, `default`; `cached(key)` returns the cached value or none;
`NoFallbackLeftError` (Java `NoFallbackLeftException`, Go `ErrNoFallbackLeft`, Rust
`FallbackError`, R `no_fallback_left_error`) carries the failure of every step tried.

**Rules.**

1. Try the primary. On success store the value in the cache under `key` (replacing the
   old one) and return it with source `primary`.
2. On failure, if the cache has a value for `key` return it with source `cache`. A cache
   miss counts as a failed fallback.
3. Otherwise call the default supplier, if any; its value has source `default`. A failing
   default supplier is one more failed fallback, and is **not** cached.
4. When nothing is left, raise `NoFallbackLeftError`. Failures never touch the cache, and
   the cache is per key.

**Fixture `fallback.json`.** `cases[]` of `{name, default, requests, expected}`.
`default` is the static default value or `null` (no default). Each request is
`{key, primary: "ok", value}` (the primary returns `value`) or `{key, primary: "fail"}`.
`expected[i]` is `{value, source}` or `"error"`.

---

## 5. `healthcheck`

**Scenario.** An order service exposes `/health/live` and `/health/ready`. Its components
are `database` and `payments-api` (critical) and `recommendations` (non-critical).

**Concepts and names.**

| Concept | Name |
|---|---|
| Status | `HealthStatus` with `UP`, `DEGRADED`, `DOWN` (upper case strings) |
| One check's answer | `CheckResult(status, details)` (`status` is `UP` or `DOWN`; `details` is a string) |
| Registry and probes | `HealthChecker(clock, ttl_ms, liveness_probe=None)`; `register(name, critical, check)`; `readiness() -> HealthReport`; `liveness() -> HealthReport` |
| Report | `HealthReport(status, http_status, components)` where `components` maps name → `ComponentHealth(name, status, critical, details)` (empty for liveness) |

**Rules.**

* A check that raises/returns an error counts as `DOWN` with the error message as its
  details; one broken check never breaks the endpoint.
* Readiness runs every registered check (in name order), each result cached per
  component for `ttl_ms`: a cached result is reused while `now - checked_at < ttl_ms`;
  at exactly `ttl_ms` the check runs again. `ttl_ms = 0` disables caching.
* Aggregate: any **critical** component `DOWN` → `DOWN`; otherwise any component
  `DOWN` → `DEGRADED`; otherwise (including no components) `UP`.
* HTTP mapping for readiness: `UP` → 200, `DEGRADED` → 200 (still serve traffic, just
  without the optional feature), `DOWN` → 503.
* Liveness **never** runs the component checks: a database outage must not make the
  orchestrator restart every instance. It calls only the liveness probe (default: always
  `UP`), is not cached, and maps `UP` → 200, `DOWN` → 503.

**Errors.** `ttl_ms < 0`; registering a name twice; an empty name.

**Fixture `healthcheck.json`.** `cases[]` of `{name, ttl_ms, components, ops, expected}`.
`components` is `[[name, critical], ...]`, registered in that order with a scripted check.
Ops: `["set", name, "UP" | "DOWN" | "THROW"]` → `null` (changes what the scripted check
returns; `THROW` makes it raise); `["set_live", bool]` → `null` (the liveness probe
answers `UP` when true, `DOWN` when false); `["readiness", t]` → `{status, http_status,
components: {name: status}}`; `["liveness", t]` → `{status, http_status}`;
`["runs", name]` → how many times that component's check has actually run.

---

## Integration (every language)

* `rate limiter → bulkhead → timeout → fallback` on one request path: a request is first
  checked by the rate limiter (429 with `retry_after_ms`), then the primary call runs in
  the `catalog`/`payments` bulkhead and under a request deadline, and any bulkhead
  rejection or timeout is served by the fallback chain; a health check component reports
  a saturated bulkhead as `DOWN` (non-critical), so readiness is `DEGRADED`.
* One test combining a resilience lesson with the existing `circuitbreaker` or `retry`
  lesson.
