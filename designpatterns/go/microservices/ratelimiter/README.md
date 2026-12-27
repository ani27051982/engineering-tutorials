# Rate Limiter (token bucket per API key) (Go)

**What it is.** Limit how fast each client may call a service, at the
edge of the service. Every API key has its own **token bucket** holding up
to `capacity` tokens; a request takes one token and tokens flow back at
`refill_per_second`. A full bucket allows a burst of `capacity` requests,
after which the client gets the steady rate. A partner key can get higher
limits through a per-key override.

Code: ratelimiter.go (unit tests in ratelimiter_test.go).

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

| Item | Meaning |
|---|---|
| `New(capacity, refillPerSecond int64, now func() time.Time) (*Limiter, error)` | `ErrInvalidLimits` if either `< 1` or above `MaxLimit` |
| `(*Limiter).TryAcquire(key) (Decision, error)` | `Decision{Allowed, RetryAfter time.Duration, Remaining}`; `ErrEmptyKey` |
| `(*Limiter).SetOverride(key, capacity, refillPerSecond) error` | per-key limits (settle old rate, then clamp) |
| `(*Limiter).LimitsFor(key) (capacity, refillPerSecond int64)` | limits in force for the key |

Safe for concurrent use.

## Usage

```go
limiter, _ := ratelimiter.New(2, 1, time.Now)
limiter.SetOverride("partner-key", 100, 50)
d, err := limiter.TryAcquire(r.Header.Get("X-API-Key"))
if err == nil && !d.Allowed {
	w.Header().Set("Retry-After-Ms", strconv.FormatInt(d.RetryAfter.Milliseconds(), 10))
	w.WriteHeader(http.StatusTooManyRequests)
	return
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

## How to run

Run the demo from the Go folder; it walks through this pattern step by step,
including an edge case and an error path, and prints the result of each step.

```bash
cd designpatterns/go
go run ./microservices/ratelimiter/demo
```

Go cannot put a runnable `main` in a library package, so the demo lives in
`demo/main.go` next to the lesson, as its own `package main` that imports the
lesson package.
