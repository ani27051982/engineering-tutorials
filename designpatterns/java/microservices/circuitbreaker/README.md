# Circuit Breaker

Package `microservices.circuitbreaker` · tests: `tests/unit/microservices/circuitbreaker/`, plus the integration and regression suites.

## How to run

`CircuitBreaker.java` has a `main` that runs this lesson on a small example and prints one line per step: consecutive failures trip the breaker OPEN, calls are then rejected without reaching the backend, after the reset timeout one trial call is let through (HALF_OPEN), and its success closes the breaker again; a failed trial re-opens it.
Run it from the language folder:

```bash
cd designpatterns/java
make run CLASS=microservices.circuitbreaker.CircuitBreaker
# or without make:
mvn -q compile && java -cp target/classes microservices.circuitbreaker.CircuitBreaker
```

## Concept
Stops calling a failing dependency for a while so it can recover and callers fail fast. States CLOSED, OPEN, HALF_OPEN, exactly as `circuitbreaker.json`, with an injected clock.

## When to use it
- Remote calls that can fail or hang (HTTP services, databases, payment providers).
- Protecting a struggling service from retry storms.

## Trade-offs
| Pro | Con |
|---|---|
| Fail fast instead of waiting on timeouts | Some requests fail that might have succeeded |
| Gives the dependency room to recover | Thresholds and timeouts need tuning |
| Composes with retry and fallbacks | In-process state: each instance has its own breaker |

```
CLOSED    --failure #threshold------------> OPEN      (openedAt = now)
CLOSED    --success-----------------------> CLOSED    (failures = 0)
OPEN      --call before timeout-----------> OPEN      rejected, action not run
OPEN      --call at/after timeout---------> HALF_OPEN trial call
HALF_OPEN --success-----------------------> CLOSED
HALF_OPEN --failure-----------------------> OPEN      (openedAt = now, fresh timeout)
```
Failures are consecutive. The OPEN to HALF_OPEN move happens lazily on the next call, so `state()` reports OPEN until someone calls. The action runs outside the lock. While the half-open trial runs, other callers are rejected, so a recovering service gets one request and not a stampede. A call that started before the last state change no longer counts when it finishes: a slow old success must not close an open breaker.

## API
| Member | Meaning |
|---|---|
| `CircuitBreaker(failureThreshold, resetTimeoutMillis, LongSupplier clock)` | |
| `<T> T call(Supplier<T>)` | rejected: `CircuitOpenException`; action failures are recorded and rethrown |
| `state()`, `consecutiveFailures()` | |

## Usage
```java
CircuitBreaker breaker = new CircuitBreaker(5, 30_000, System::currentTimeMillis);
try {
    return breaker.call(() -> inventoryClient.stock(sku));
} catch (CircuitOpenException e) {
    return cachedStock(sku); // fallback
}
```

## Common mistakes
- Counting answers that say nothing about the dependency's health. Every error
  counts here, so a burst of 404s or validation errors would open the breaker:
  handle those inside the operation passed to `call`.
- Not resetting `openedAt` when the half-open trial fails (the next call goes straight through again).
- Counting total instead of consecutive failures.
- Retrying `CircuitOpenException` (pointless and noisy).
- Protecting a call that has no timeout. A trial that never returns keeps the
  breaker half open and every other caller rejected, so give the call a
  [timeout](../timeout/README.md).
