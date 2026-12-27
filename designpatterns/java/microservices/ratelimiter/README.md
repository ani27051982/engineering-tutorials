# Rate Limiter (token bucket per API key) (Java)

**What it is.** Limit how fast each client may call a service, at the
edge of the service. Every API key has its own **token bucket** holding up
to `capacity` tokens; a request takes one token and tokens flow back at
`refill_per_second`. A full bucket allows a burst of `capacity` requests,
after which the client gets the steady rate. A partner key can get higher
limits through a per-key override.

Code: RateLimiter.java, RateLimitDecision.java.

## How to run

`RateLimiter.java` has a `main` that runs this lesson on a small example and prints one line per step: every API key has its own token bucket, a burst up to the capacity is allowed, the next request is refused with a `retryAfterMillis` hint, tokens refill over time, a partner key gets an override with a bigger bucket, and a blank key is rejected.
Run it from the language folder:

```bash
cd designpatterns/java
make run CLASS=microservices.ratelimiter.RateLimiter
# or without make:
mvn -q compile && java -cp target/classes microservices.ratelimiter.RateLimiter
```

## How it works

All maths is in integers. A bucket holds **milli-tokens** (1 token = 1000);
`refill_per_second` tokens per second is exactly `refill_per_second`
milli-tokens per millisecond, so no division is needed and no fraction is
lost between requests.

```text
first request of a key  -> bucket starts full (capacity * 1000)
before each decision    -> milli = min(capacity * 1000, milli + elapsed_ms * refill_per_second)
milli >= 1000           -> allowed, take 1000, remaining = milli / 1000 (whole tokens)
otherwise               -> rejected, nothing taken,
                           retry_after_ms = ceil((1000 - milli) / refill_per_second)
```

* `retry_after_ms` is rounded **up**, so a client that waits exactly that
  long succeeds. A gateway answers 429 with a `Retry-After` header; that
  header counts whole seconds, so the gateway rounds the milliseconds up.
* Keys never share a bucket.
* A clock that goes backwards adds nothing and does not move the last
  refill time back.
* `set_override(key, capacity, refill)`: an existing bucket is first
  refilled up to now at the **old** rate, then clamped to the new capacity
  (an override never hands out free tokens); a new key simply starts full at
  the new capacity.

Time comes from an injected clock. Behaviour matches
`fixtures/regression/ratelimiter.json`.

## When to use it

* Public or partner APIs: protect the service (and its dependencies) from
  one noisy client, and enforce plan limits fairly per key.
* In front of expensive endpoints (search, exports) where a burst from one
  caller would hurt everyone else.

## Trade-offs

* **Pro:** simple, O(1) per request, allows short bursts while enforcing a
  long-term rate; `retry_after_ms` tells well-behaved clients when to come
  back.
* **Con:** one in-process bucket per instance. Behind a load balancer with N
  instances each key gets up to N times the limit unless the buckets live in
  a shared store (Redis) or traffic is sharded by key.
* Buckets for keys that stop calling stay in memory; a production limiter
  evicts idle buckets.
* Alternatives: fixed window (simpler, bursty at window edges), sliding
  window log (exact, more memory), leaky bucket (smooth output, no bursts).

## Public API

| Member | Meaning |
|---|---|
| `new RateLimiter(capacity, refillPerSecond, LongSupplier clock)` | `IllegalArgumentException` if either limit `< 1` or above `MAX_LIMIT` |
| `RateLimitDecision tryAcquire(apiKey)` | record `(allowed, retryAfterMillis, remaining)`; empty key throws |
| `void setOverride(apiKey, capacity, refillPerSecond)` | per-key limits (settle old rate, then clamp) |
| `long[] limitsFor(apiKey)` | `{capacity, refillPerSecond}` in force for the key |

## Usage

```java
ManualClock clock = new ManualClock(0);           // from microservices.timeout, or any LongSupplier
RateLimiter limiter = new RateLimiter(2, 1, clock);
limiter.setOverride("partner-key", 100, 50);
RateLimitDecision d = limiter.tryAcquire("free-key");
if (!d.allowed()) {
    return Response.status(429).header("Retry-After-Ms", d.retryAfterMillis());
}
```

## Common mistakes

* Refilling whole tokens and moving the last-refill time to now: the
  fraction is lost on every request and steady clients get less than paid for.
* Rounding `retry_after_ms` down: the client comes back 1 ms too early and is
  rejected again.
* A negative elapsed time after a clock step subtracting tokens (or, with
  unsigned maths, wrapping to a huge refill).
* An override that resets the bucket to full, handing out free tokens.
* One global bucket for all clients, so one client can starve the others.
