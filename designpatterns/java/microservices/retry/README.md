# Retry with exponential backoff

Package `microservices.retry` · tests: `tests/unit/microservices/retry/`, plus the integration and regression suites.

## Concept
Re-runs a failing call, waiting `min(base * multiplier^i, maxDelay)` before retry `i`. Sleep is injected (tests record delays), jitter is an optional hook that defaults to none, and a predicate decides which failures are retryable. Matches `retry.json`.

## When to use it
- Transient failures: timeouts, 503s, lost connections, optimistic-lock conflicts.
- Only for idempotent operations (or ones carrying an idempotency key).

## Trade-offs
| Pro | Con |
|---|---|
| Hides short blips from callers | Adds latency; multiplies load on a struggling service |
| Backoff spreads load over time | Non-idempotent calls may run twice |
| | Without jitter, many clients retry in lock-step |

No sleep follows the last attempt. Delays are computed by repeated multiplication that stops at the cap, so huge attempt numbers cannot overflow (named regression test). Put the circuit breaker *inside* the retry and mark `CircuitOpenException` as non-retryable, as the integration test does.

## API
| Member | Meaning |
|---|---|
| `RetryConfig(maxAttempts, baseDelayMillis, multiplier, maxDelayMillis)` | validated; `delayFor(i)` |
| `Sleeper.sleep(millis)`, `Sleeper.real()` | injected wait |
| `RetryPolicy(config, sleeper[, jitter, retryOn])` | |
| `<T> T execute(Supplier<T>)` | gives up with `RetryExhaustedException` (`attempts()`, cause = last failure) |

## Usage
```java
RetryPolicy retry = new RetryPolicy(new RetryConfig(4, 100, 2, 2_000), Sleeper.real(),
        d -> ThreadLocalRandom.current().nextLong(d + 1),          // full jitter
        e -> !(e instanceof CircuitOpenException));
String body = retry.execute(() -> client.get("/stock/A1"));
```

## Common mistakes
- Retrying non-idempotent operations such as "charge card" without an idempotency key.
- Sleeping after the final attempt.
- `Math.pow` overflow for large attempt counts; unbounded delays without a cap.
- Swallowing `InterruptedException` while sleeping.
