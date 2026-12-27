# Circuit Breaker

**Stop calling a dependency that keeps failing, then probe it carefully.**

```text
CLOSED --threshold consecutive failures--> OPEN
OPEN   --reset timeout elapsed, next call--> HALF_OPEN
HALF_OPEN --trial succeeds--> CLOSED
HALF_OPEN --trial fails-----> OPEN (timeout restarts)
```

Behaviour matches `fixtures/regression/circuitbreaker.json`.

## Rules

- In CLOSED, each failure increments a counter; any success resets it to 0.
- When the counter reaches `failure_threshold`, the breaker opens and records
  the time.
- In OPEN, calls are rejected with `CircuitOpenError` without running the
  operation, until `now - opened_at >= reset_timeout_ms`.
- The first call after that is a trial (HALF_OPEN). Success closes the
  breaker; failure reopens it with a **fresh** `opened_at`.
- State changes only inside `call()`; reading `state` does not advance time.
- Thread-safe. In HALF_OPEN only one trial runs at a time; concurrent callers
  are rejected until it finishes. A call that started before the last state
  change no longer counts when it finishes: a slow old success must not close
  an open breaker.

## When to use

- Calls to a remote dependency that can be slow or down, where failing fast is
  better than piling up timeouts (and better for the dependency's recovery).

## Trade-offs

- Pro: fast failure, protects both sides, self-healing.
- Con: tuning: a threshold too low trips on noise, too high reacts late.
- Con: while open, even requests that would have succeeded are rejected.
- Combine with retry carefully: retry *inside* the breaker's failures, and never
  retry a `CircuitOpenError` (see the integration test).

## API

| Member | Meaning |
|---|---|
| `CircuitBreaker(failure_threshold, reset_timeout_ms, clock)` | `clock()` returns ms; threshold >= 1 |
| `call(operation)` | Returns the result; re-raises its error; or raises `CircuitOpenError` |
| `state` | `BreakerState.CLOSED / OPEN / HALF_OPEN` (a `StrEnum`) |
| `failure_count` | Consecutive failures while closed |
| `CircuitOpenError.http_status` | `503`, used by the API gateway |

## Usage

```python
from microservices.circuitbreaker import BreakerState, CircuitBreaker, CircuitOpenError

now = [0]
breaker = CircuitBreaker(failure_threshold=1, reset_timeout_ms=100, clock=lambda: now[0])

def down() -> str:
    raise ConnectionError("down")

try:
    breaker.call(down)
except ConnectionError:
    pass
assert breaker.state is BreakerState.OPEN
now[0] = 100
assert breaker.call(lambda: "back") == "back"
assert breaker.state is BreakerState.CLOSED
```

## Common mistakes

- Counting answers that say nothing about the dependency's health. Every error
  counts here, so a burst of 404s or validation errors would open the breaker:
  handle those inside the operation passed to `call`.
- Not restarting the timeout after a failed trial (traffic floods back at once).
- Counting total failures instead of consecutive ones.
- Reading the wall clock directly, which makes tests slow and flaky.
- Protecting a call that has no timeout. A trial that never returns keeps the
  breaker half open and every other caller rejected, so give the call a
  [timeout](../timeout/README.md).

## How to run

The `main()` at the end of [circuit_breaker.py](circuit_breaker.py) is a
runnable demo (the breaker trips after repeated failures, short-circuits, then
recovers through HALF_OPEN); run it from the language folder:

```bash
cd designpatterns/python
python3 -m microservices.circuitbreaker.circuit_breaker
```
