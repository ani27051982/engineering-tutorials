# Saga (R)

**What it is.** A business transaction that spans several services is split into local
steps, each paired with a compensating action. There is no distributed rollback: when a
step fails, the orchestrator runs the compensations of the already completed steps in
**reverse** order.

Log format (matches `fixtures/regression/saga.json`): `do:<step>`, `fail:<step>`,
`undo:<step>`. The failing step is not compensated, because it never completed.

| Status | Meaning |
|---|---|
| `COMPLETED` | every step ran |
| `COMPENSATED` | a step failed and every completed step was undone |
| `COMPENSATION_FAILED` | a compensation also failed (`undo-failed:<step>` in the log); needs a human |

**When to use it.** Multi-service workflows (order → payment → shipping) where a
distributed transaction (2PC) is unavailable or too costly.

## Trade-offs

| Pros | Cons |
|---|---|
| No locks across services | Intermediate states are visible to others |
| Each service keeps its own local transactions | Every step needs a correct, idempotent compensation |
| Clear audit log | Compensations can fail too |

This is the *orchestrated* variant (one coordinator). The alternative, *choreography*,
lets services react to each other's events and has no central coordinator.

## API

| Name | Purpose |
|---|---|
| `saga_step(name, action, compensate)` | Step definition; functions take a shared `context` env |
| `SagaOrchestrator$new(steps)`, `$add_step(step)` | Build |
| `$execute(context = NULL)` | `list(status, log, error, context)` |

## Usage

```r
saga <- SagaOrchestrator$new(list(
  saga_step("reserve_stock", function(ctx) inv$reserve("MUG", 1), function(ctx) inv$release("MUG", 1)),
  saga_step("charge_card", function(ctx) ctx$pid <- pay$charge("alice", 800), function(ctx) pay$refund(ctx$pid))
))
saga$execute()$status
```

## Common mistakes

* Treating a timeout as a clean failure. A charge that timed out may have gone
  through, and this saga would not refund it, because it takes a failed step as
  one that had no effect. Ask the service what happened to that order id, or
  make the compensation safe to run when the action never did and run it too.
* Keeping the progress only in memory, as this small version does: if the
  orchestrator crashes half-way, nobody runs the compensations. Real
  orchestrators store each step before they run it and continue from there.
* Compensating in forward order, or compensating the step that failed.
* Stopping at the first failed compensation and leaving others un-undone.
* Compensations that are not idempotent (they may be retried).

## How to run

`saga.R` ends with a demo that exercises this lesson and prints each step; it sits in an
`if (sys.nframe() == 0L)` block, so it runs only when the file is executed as a script,
never when `load_all.R` or the tests source it:

```bash
cd designpatterns/r
Rscript microservices/saga/saga.R
```
