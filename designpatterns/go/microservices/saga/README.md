# Saga (orchestrated) (Go)

**What it is.** A business transaction across several services, each with its
own database, so no single ACID transaction is possible. Every step has an
action and a compensation (a semantic undo: refund for charge, release for
reserve). The orchestrator runs actions in order; on a failure it runs the
compensations of the *completed* steps in reverse order.

**When to use it.** Order placement, travel booking, money movement across
services: anything that spans services and must end consistent.

## Behaviour (matches `fixtures/regression/saga.json`)

Log entries `do:<step>`, `fail:<step>`, `undo:<step>`; status `COMPLETED` or
`COMPENSATED`. The failed step itself is not compensated (it did not commit).
Extension beyond the fixture: if a compensation fails, the saga logs
`undo-failed:<step>`, still compensates the remaining steps and ends as
`COMPENSATION_FAILED`.

## Trade-offs

* Pro: no distributed locks or two-phase commit; each service stays autonomous.
* Con: no isolation, so other readers may see intermediate states (stock
  reserved, payment pending). Compensations must be idempotent and must
  eventually succeed (retries, a dead-letter queue, a human).
* Orchestration (this example) keeps the flow in one place; choreography
  (services reacting to each other's events) avoids a coordinator but spreads
  the flow out.

## API

```go
func New() *Saga
func (s *Saga) Add(name string, action, compensate func() error) *Saga // panics on nil action
func (s *Saga) Run() Result   // Result{Status, Log, Err}
const Completed, Compensated, CompensationFailed Status
```

## Usage

```go
r := saga.New().
    Add("reserve_stock", reserve, release).
    Add("charge_card", charge, refund).
    Add("ship", ship, cancelShipment).
    Run()
if r.Status != saga.Completed { log.Println(r.Log, r.Err) }
```

The integration test `saga_facade_test.go` builds these steps on the facade's
`Inventory`, `Payment` and `Shipping`.

## Common mistakes

* Treating a timeout as a clean failure. A charge that timed out may have gone
  through, and this saga would not refund it, because it takes a failed step as
  one that had no effect. Ask the service what happened to that order id, or
  make the compensation safe to run when the action never did and run it too.
* Keeping the progress only in memory, as this small version does: if the
  orchestrator crashes half-way, nobody runs the compensations. Real
  orchestrators store each step before they run it and continue from there.
* Compensating the step that failed.
* Compensating in forward order.
* Stopping at the first failed compensation, which strands the others.

## How to run

Run the demo from the Go folder; it walks through this pattern step by step,
including an edge case and an error path, and prints the result of each step.

```bash
cd designpatterns/go
go run ./microservices/saga/demo
```

Go cannot put a runnable `main` in a library package, so the demo lives in
`demo/main.go` next to the lesson, as its own `package main` that imports the
lesson package.
