# Circuit Breaker (Node.js)

**What it is.** A guard around calls to a dependency that stops calling it
after repeated failures, then probes carefully for recovery.

| State | Behaviour |
|---|---|
| `CLOSED` | calls pass; consecutive failures are counted; `failureThreshold` in a row → `OPEN`; a success resets the count |
| `OPEN` | calls are rejected at once with `CircuitOpenError` until `resetTimeoutMs` has passed |
| `HALF_OPEN` | one trial call: success → `CLOSED`, failure → `OPEN` (new timeout) |

Matches `fixtures/regression/circuitbreaker.json`. OPEN → HALF_OPEN happens
lazily on the next call, so there are no timers. Time comes from an injected
`now()`.

**When to use it.** Remote calls that can hang or fail in bursts, where
waiting on a dead service wastes threads, sockets or the user's time.

## Trade-offs

- **Pro:** fails fast; gives the dependency room to recover.
- **Con:** a few real requests fail while the breaker is open even if the
  service just came back; tune threshold and timeout per dependency.
- **Note:** while HALF_OPEN, only one trial may be in flight. With async code
  many calls can arrive at once; letting them all through would hit the
  recovering service with exactly the burst the breaker exists to prevent.
  For the same reason a call that started before the last state change no
  longer counts when it finishes: a slow old success must not close an open
  breaker.

## API

| Member | Description |
|---|---|
| `new CircuitBreaker({ failureThreshold, resetTimeoutMs, now })` | |
| `call(operation)` | `Promise` of the result; rejects with the operation's error or `CircuitOpenError` |
| `state`, `failureCount` | |
| `CircuitOpenError` | `statusCode = 503`, `retryAfterMs` |

## Usage

```js
const breaker = new CircuitBreaker({ failureThreshold: 3, resetTimeoutMs: 1000 });
const stock = await breaker.call(() => inventoryClient.get('A1'));
```

## Common mistakes

- Counting answers that say nothing about the dependency's health. Every error
  counts here, so a burst of 404s or validation errors would open the breaker:
  handle those inside the operation passed to `call`.
- Counting total failures instead of consecutive ones.
- Forgetting to restart the timeout when a half-open trial fails.
- Retrying `CircuitOpenError` inside a retry loop (use `shouldRetry`).
- Protecting a call that has no timeout. A trial that never returns keeps the
  breaker half open and every other caller rejected, so give the call a
  [timeout](../timeout/README.md).

## How to run

`circuit-breaker.js` ends with a `main()` that demonstrates the pattern step by step;
run the file directly from the language folder (importing it does not run the
demo):

```bash
cd designpatterns/nodejs
node microservices/circuitbreaker/circuit-breaker.js
```
