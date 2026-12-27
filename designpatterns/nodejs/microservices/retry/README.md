# Retry with exponential backoff (Node.js)

**What it is.** Re-run a failed operation a limited number of times, waiting
longer before each retry: `min(baseDelayMs * multiplier^i, maxDelayMs)` before
retry `i + 1`. There is no wait after the final attempt.

Matches `fixtures/regression/retry.json`, e.g. base 100, multiplier 2, cap
300, 4 attempts → delays `[100, 200, 300]`.

**When to use it.** Transient failures: timeouts, dropped connections, 503s.
Not for errors that will never succeed (validation errors); return `false`
from `shouldRetry` for those.

## Trade-offs

- **Pro:** hides blips from callers.
- **Con:** adds latency; retries multiply load on a struggling service
  (combine with a circuit breaker and a cap).
- **Con:** only safe for idempotent operations, or with an idempotency key.

`sleep` is injected so tests run instantly and record delays. The optional
`jitter(delayMs, retryIndex)` hook spreads clients apart; it defaults to none
so behaviour is deterministic.

## API

| Member | Description |
|---|---|
| `new RetryPolicy({ maxAttempts, baseDelayMs, multiplier, maxDelayMs, sleep, jitter, shouldRetry })` | |
| `policy.delayFor(i)` | backoff before retry `i + 1` |
| `policy.execute(op)` | `op(attempt)` with 1-based attempt; rejects with `RetryExhaustedError` (`attempts`, `cause`) |
| `retry(op, options)` | one-shot helper |
| `realSleep(ms)` | timer-based default sleeper |

## Usage

```js
const body = await retry((attempt) => fetchInventory(), {
  maxAttempts: 4, baseDelayMs: 100, multiplier: 2, maxDelayMs: 1000,
});
```

## Common mistakes

- Capping each delay but not the total. Every attempt can also run into its own
  timeout, and the caller waits for all of them; give the whole operation a
  deadline too (`../timeout`).
- Sleeping after the last attempt (wasted time; regression test).
- No cap on the delay.
- Retrying non-idempotent writes without an idempotency key.

## How to run

`retry.js` ends with a `main()` that demonstrates the pattern step by step;
run the file directly from the language folder (importing it does not run the
demo):

```bash
cd designpatterns/nodejs
node microservices/retry/retry.js
```
