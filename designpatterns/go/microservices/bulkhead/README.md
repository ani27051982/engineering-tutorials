# Bulkhead (Go)

**What it is.** Give every downstream dependency its own small pool of
concurrent-call slots (and its own short waiting queue), the way a ship's
bulkheads split the hull so one leak cannot sink the whole ship. An order
service that calls `payments` and `catalog` gets one bulkhead per
dependency, so a slow `payments` service that holds all of *its* slots
cannot take any of `catalog`'s.

Code: bulkhead.go (unit tests in bulkhead_test.go).

## How it works

```text
acquire(id)  slot free                        -> active    (runs now)
             all slots busy, queue has room   -> queued    (FIFO, waits)
             all slots busy, queue full       -> rejected  (fail fast, counted)
release(id)  queue not empty -> the OLDEST queued call takes the freed slot
```

* Invariant: the queue is only non-empty while every slot is taken, so a new
  call can never overtake one that is already waiting.
* `acquire`/`release` model calls that span time (start now, finish later);
  that is how the queue becomes visible in a deterministic, single-threaded
  lesson.
* The call wrapper (`execute`) runs one call in a free slot and **always**
  releases the slot afterwards, also when the call fails. A synchronous
  caller cannot wait in the queue, so the wrapper rejects at once when no
  slot is free (and counts the rejection).
* A registry keeps one bulkhead per downstream name. Counters (`active`,
  `queued`, `rejected`, `saturated`) feed dashboards and health checks.

Behaviour matches `fixtures/regression/bulkhead.json`.

## When to use it

* A service calls several dependencies and one of them can become slow
  (timeouts, GC pauses, a struggling database).
* You want a slow dependency to cost you *only* its own feature, not every
  request thread or connection in the process.
* Pair it with a timeout (slots are freed in bounded time) and a fallback
  (a rejected call still gets an answer).

## Trade-offs

* **Pro:** failure isolation; predictable resource use per dependency; a
  clear saturation signal for health checks and autoscaling.
* **Con:** you must size each pool. Too small rejects healthy traffic; too
  large isolates nothing. Idle slots of one pool cannot help another.
* **Queue vs reject:** a short queue absorbs bursts; a long queue only adds
  latency in front of a dependency that is already too slow. `max_queue = 0`
  means "fail fast".

## Public API

| Item | Meaning |
|---|---|
| `New(name, maxConcurrent, maxQueue) (*Bulkhead, error)` | `ErrInvalidConfig` if `maxConcurrent < 1` or `maxQueue < 0` |
| `(*Bulkhead).Acquire(id) (Admission, error)` | `Active`, `Queued`, `Rejected` (`String()` gives `"active"`...); `ErrDuplicateCall` |
| `(*Bulkhead).Release(id) (promoted string, ok bool, err error)` | `ok` is false when nobody waited; `ErrNotActive` |
| `(*Bulkhead).Execute(fn func() error) error` | runs in a slot, always releases; `ErrBulkheadFull` when full |
| `ActiveCount()`, `QueuedCount()`, `RejectedCount()`, `IsSaturated()`, `MaxConcurrent()` | counters |
| `NewRegistry()`, `Register(...)`, `Get(name)`, `Names()` | `ErrDuplicateName`, `ErrUnknownBulkhead` |

All methods are safe for concurrent use.

## Usage

```go
reg := bulkhead.NewRegistry()
payments, _ := reg.Register("payments", 1, 1)
payments.Acquire("p1") // Active
payments.Acquire("p2") // Queued
payments.Acquire("p3") // Rejected
next, _, _ := payments.Release("p1") // "p2": the oldest waiter takes the slot

catalog, _ := reg.Register("catalog", 2, 0)
err := catalog.Execute(func() error { return fetchPage("sku-1") }) // payments cannot block this
if errors.Is(err, bulkhead.ErrBulkheadFull) { /* fall back */ }
```

## Common mistakes

* One shared pool for every dependency: that is exactly the coupling the
  pattern removes.
* Releasing the slot only on success: every failure leaks a slot until the
  bulkhead rejects everything.
* Promoting the newest queued call (LIFO) instead of the oldest: the first
  caller can starve.
* Letting the synchronous wrapper grab a free slot while others wait in the
  queue (it would overtake them).
* No timeout on the protected call: a hung call holds its slot forever.

## How to run

Run the demo from the Go folder; it walks through this pattern step by step,
including an edge case and an error path, and prints the result of each step.

```bash
cd designpatterns/go
go run ./microservices/bulkhead/demo
```

Go cannot put a runnable `main` in a library package, so the demo lives in
`demo/main.go` next to the lesson, as its own `package main` that imports the
lesson package.
