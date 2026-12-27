# Saga (orchestration)

**A business transaction across services as a sequence of local steps, each
with a compensating action.** If a step fails, the orchestrator undoes the
steps that already succeeded, newest first.

Behaviour matches `fixtures/regression/saga.json`.

```text
do:reserve_stock -> do:charge_card -> fail:ship
                    undo:charge_card <- undo:reserve_stock
```

## Rules

- Steps run in order; the first exception stops the forward path.
- The failing step is logged as `fail:<name>` and is **not** compensated (it is
  assumed to have had no effect).
- Completed steps are compensated in reverse order (`undo:<name>`).
- Status: `COMPLETED`, `COMPENSATED`, or `COMPENSATION_FAILED` when a
  compensation itself raised (logged as `undo-failed:<name>`; the remaining
  compensations still run). `run()` never raises.

## When to use

- A transaction spans services with their own databases, so a distributed
  ACID transaction (two-phase commit) is unavailable or too costly.

## Trade-offs

- Pro: no global locks; each service keeps its own data.
- Con: no isolation: other requests can see intermediate states (stock reserved,
  payment not yet taken).
- Con: compensations are *semantic* undo (a refund, not a deleted charge) and
  must be idempotent, because real systems retry them.
- Orchestration (this tutorial: one coordinator) vs choreography (services
  react to each other's events): orchestration is easier to follow and test.

## API

| Member | Meaning |
|---|---|
| `SagaStep(name, action, compensation=no-op)` | Frozen dataclass |
| `Saga(steps).run()` | Returns `SagaResult(status, log, error)` |
| `SagaStatus` | `COMPLETED`, `COMPENSATED`, `COMPENSATION_FAILED` (a `StrEnum`) |

## Usage

```python
from microservices.saga import Saga, SagaStatus, SagaStep

stock = {"book": 5}

def charge() -> None:
    raise RuntimeError("card declined")

saga = Saga([
    SagaStep("reserve_stock", lambda: stock.update(book=stock["book"] - 1),
             lambda: stock.update(book=stock["book"] + 1)),
    SagaStep("charge_card", charge),
])
result = saga.run()
assert result.status is SagaStatus.COMPENSATED
assert result.log == ["do:reserve_stock", "fail:charge_card", "undo:reserve_stock"]
assert stock == {"book": 5}
```

## Common mistakes

- Treating a timeout as a clean failure. A charge that timed out may have gone
  through, and this saga would not refund it, because it takes a failed step as
  one that had no effect. Ask the service what happened to that order id, or
  make the compensation safe to run when the action never did and run it too.
- Keeping the progress only in memory, as this small version does: if the
  orchestrator crashes half-way, nobody runs the compensations. Real
  orchestrators store each step before they run it and continue from there.
- Compensating the failed step too (it never took effect).
- Compensating in forward order.
- Stopping at the first failed compensation, leaving the rest undone.
- Non-idempotent compensations (a double refund).

## How to run

The `main()` at the end of [saga.py](saga.py) is a runnable demo (a three-step
order saga that completes, compensates, and fails to compensate); run it from
the language folder:

```bash
cd designpatterns/python
python3 -m microservices.saga.saga
```
