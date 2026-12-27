# Retry with exponential backoff (Go)

**What it is.** Call again after a failure, waiting longer each time:

```
delay before retry i (0-based) = min(BaseDelay * Multiplier^i, MaxDelay)
```

There is no wait after the last attempt.

**When to use it.** Transient failures: timeouts, connection resets, 503s.
Not for errors a retry cannot fix (bad input, auth, an open circuit breaker):
`Retryable` lets those fail fast.

## Behaviour (matches `fixtures/regression/retry.json`)

Example `MaxAttempts 4, BaseDelay 100ms, Multiplier 2, MaxDelay 300ms` and
four failures: delays `100, 200, 300` ms, 4 attempts, error.

## Trade-offs

* Pro: rides out short outages automatically.
* Con: multiplies load on a struggling service; always cap attempts and delay,
  add jitter when many clients retry together, and pair with a circuit breaker.
* Retries are only safe for idempotent operations (or with idempotency keys).

## API

```go
type Policy struct {
    MaxAttempts int; BaseDelay time.Duration; Multiplier int; MaxDelay time.Duration
    Sleep     func(time.Duration)                 // nil -> time.Sleep
    Jitter    func(time.Duration) time.Duration   // nil -> no jitter
    Retryable func(error) bool                    // nil -> retry everything
}
func (p Policy) Validate() error                  // ErrInvalidPolicy
func (p Policy) Delay(i int) time.Duration
func (p Policy) Do(fn func(attempt int) error) (attempts int, err error)
// on give-up: errors.Is(err, ErrExhausted) && errors.Is(err, lastErr)
```

## Usage

```go
p := retry.Policy{MaxAttempts: 4, BaseDelay: 100 * time.Millisecond, Multiplier: 2, MaxDelay: time.Second}
n, err := p.Do(func(int) error { return client.Call() })
```

Production code would usually also take a `context.Context` and stop waiting
when it is cancelled; it is left out to keep the lesson small.

## Common mistakes

* Capping each delay but not the total. Every attempt can also run into its own
  timeout, and the caller waits for all of them; give the whole operation a
  deadline too (`../timeout`).
* Sleeping after the final attempt.
* Computing `Multiplier^i` directly: it overflows and becomes negative.
* Retrying non-idempotent writes (double charges).
* Retrying errors that can never succeed.

## How to run

Run the demo from the Go folder; it walks through this pattern step by step,
including an edge case and an error path, and prints the result of each step.

```bash
cd designpatterns/go
go run ./microservices/retry/demo
```

Go cannot put a runnable `main` in a library package, so the demo lives in
`demo/main.go` next to the lesson, as its own `package main` that imports the
lesson package.
