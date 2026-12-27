# Retry with exponential backoff

**Try again after transient failures, waiting longer each time.**
After failed attempt `i` (0-based) the policy sleeps

```text
min(base_delay_ms * multiplier ** i, max_delay_ms)
```

and it never sleeps after the last attempt. Behaviour matches
`fixtures/regression/retry.json`: with base 100, multiplier 2, cap 300 and 4
attempts, the pauses are `100, 200, 300`.

## When to use

- Transient failures: a dropped connection, a 503, a lock timeout.
- Only for **idempotent** operations, or ones protected by an idempotency key:
  retrying "charge card" without one can charge twice.

## Trade-offs

- Pro: hides short blips from callers.
- Con: adds latency; retries multiply load on a struggling service (a "retry
  storm"). Mitigations: a cap, few attempts, jitter, and a circuit breaker.
- Jitter (random spread) stops many clients retrying in lock-step. The hook
  defaults to none so tests and fixtures are deterministic; pass for example
  `jitter=lambda d: random.randint(0, d)` ("full jitter") in production.

## API

| Member | Meaning |
|---|---|
| `RetryPolicy(max_attempts, base_delay_ms, multiplier=2, max_delay_ms=10000, sleeper=time.sleep-in-ms, jitter=None, retry_on=(Exception,))` | Validated in `__post_init__` |
| `execute(operation)` | Returns the first success; raises `RetryExhaustedError` (with `attempts`, `last_error`, chained `__cause__`) |
| `delay_for(i)` | The capped pause after failed attempt `i` |

Exceptions not in `retry_on` are re-raised immediately, unchanged.

## Usage

```python
from microservices.retry import RetryPolicy

slept: list[int] = []
calls = iter([ConnectionError(), ConnectionError(), "ok"])

def flaky() -> str:
    result = next(calls)
    if isinstance(result, Exception):
        raise result
    return result

policy = RetryPolicy(max_attempts=4, base_delay_ms=100, max_delay_ms=300, sleeper=slept.append)
assert policy.execute(flaky) == "ok"
assert slept == [100, 200]
```

## Common mistakes

- Capping each delay but not the total. Every attempt can also run into its own
  timeout, and the caller waits for all of them; give the whole operation a
  deadline too (`../timeout`).
- Sleeping after the final attempt (a wasted full delay before giving up).
- Retrying non-transient errors such as validation failures.
- Retrying a call the circuit breaker just rejected.
- Unbounded delays: always cap.

## How to run

The `main()` at the end of [retry_policy.py](retry_policy.py) is a runnable
demo (retry a flaky call with exponential backoff, give up after the last
attempt, skip non-retryable errors); run it from the language folder:

```bash
cd designpatterns/python
python3 -m microservices.retry.retry_policy
```
