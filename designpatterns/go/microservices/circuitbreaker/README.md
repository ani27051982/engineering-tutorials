# Circuit Breaker (Go)

**What it is.** A guard around calls to a dependency. After `threshold`
consecutive failures it *opens* and rejects calls immediately (`ErrOpen`)
instead of waiting on a service that is down. After `resetTimeout` one trial
call is let through (*half-open*): success closes the breaker, failure opens
it again with a fresh timeout.

```
CLOSED --threshold failures--> OPEN --timeout elapsed, next call--> HALF_OPEN
   ^                             ^                                   |  |
   +---------- success ----------|-----------------------------------+  |
                                 +------------- failure ----------------+
```

**When to use it.** Any remote call that can fail slowly: it protects your
threads/goroutines and gives the failing service room to recover.

## Behaviour (matches `fixtures/regression/circuitbreaker.json`)

* A success while closed resets the failure count.
* The reset timeout is inclusive (`now - openedAt >= timeout`).
* `State()` reports `OPEN` until a call arrives after the timeout.
* While a half-open trial is in flight, other callers are rejected.
* A call that started before the last state change no longer counts when it
  finishes: a slow old success must not close an open breaker. A panic counts
  as a failure.

## Trade-offs

* Pro: fail fast, less load on a sick service, natural place for metrics.
* Con: tuning threshold and timeout; one breaker per dependency (not global).
* Combine with retry carefully: do not retry `ErrOpen` (see the integration
  test, which marks it non-retryable).

## API

```go
func New(threshold int, resetTimeout time.Duration, now func() time.Time) (*Breaker, error)
func (b *Breaker) Call(fn func() error) error   // ErrOpen when rejected
func (b *Breaker) State() State                 // Closed, Open, HalfOpen; String() "CLOSED"...
var ErrOpen, ErrInvalidConfig error
```

## Usage

```go
b, _ := circuitbreaker.New(5, 30*time.Second, time.Now)
err := b.Call(func() error { return client.Ping() })
if errors.Is(err, circuitbreaker.ErrOpen) { /* serve a fallback */ }
```

## Common mistakes

* Counting answers that say nothing about the dependency's health. Every error
  counts here, so a burst of 404s or validation errors would open the breaker:
  handle those inside the operation passed to `Call`.
* Keeping the old `openedAt` when a trial fails (the next call goes straight
  through again).
* Counting total failures instead of consecutive ones.
* Calling `time.Now()` inside the breaker, which makes tests sleep.
* Protecting a call that has no timeout. A trial that never returns keeps the
  breaker half open and every other caller rejected, so give the call a
  [timeout](../timeout/README.md).

## How to run

Run the demo from the Go folder; it walks through this pattern step by step,
including an edge case and an error path, and prints the result of each step.

```bash
cd designpatterns/go
go run ./microservices/circuitbreaker/demo
```

Go cannot put a runnable `main` in a library package, so the demo lives in
`demo/main.go` next to the lesson, as its own `package main` that imports the
lesson package.
