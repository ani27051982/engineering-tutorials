# Saga (orchestrated)

Package `microservices.saga` · tests: `tests/unit/microservices/saga/`, plus the integration and regression suites.

## How to run

`SagaOrchestrator.java` has a `main` that runs this lesson on a small example and prints one line per step: an order runs as three local steps (reserve stock, charge card, ship). When every step succeeds the saga completes; when shipping fails, the orchestrator runs the compensations of the completed steps in reverse order, so stock and money end up where they started. The log shows every step.
Run it from the language folder:

```bash
cd designpatterns/java
make run CLASS=microservices.saga.SagaOrchestrator
# or without make:
mvn -q compile && java -cp target/classes microservices.saga.SagaOrchestrator
```

## Concept
Runs a business transaction that spans several services as a sequence of local steps, each with a compensating action. If step k fails, steps k-1..0 are compensated in reverse order. Log format `do:x`, `fail:x`, `undo:x` and status `COMPLETED`/`COMPENSATED`, exactly as `saga.json`.

## When to use it
- A workflow touches several services/databases and a distributed (2PC) transaction is not available or too costly.
- Every step has a meaningful business undo (refund, release stock, cancel shipment).

## Trade-offs
| Pro | Con |
|---|---|
| No distributed locks; each service commits locally | Not isolated: others can see intermediate states |
| Central orchestrator makes the flow explicit and testable | Compensations must be designed and idempotent |
| | Orchestrator state must be persisted in a real system |

Orchestration (this lesson) uses a central coordinator; choreography lets services react to each other's events instead. If a compensation itself fails, the orchestrator logs `undo-failed:x`, keeps compensating the rest and reports `COMPENSATION_FAILED` so a human or a repair job can follow up.

## API
| Member | Meaning |
|---|---|
| `SagaStep` | `name()`, `execute()`, `compensate()`; `SagaStep.of(name, action, compensation)` |
| `SagaOrchestrator(steps).run()` | returns `SagaResult(status, log, error)`; `error` is what the failed step threw, `null` when completed |
| `SagaStatus` | `COMPLETED`, `COMPENSATED`, `COMPENSATION_FAILED` |

## Usage
```java
SagaResult r = new SagaOrchestrator(List.of(
        SagaStep.of("reserve_stock", () -> inventory.reserve(sku, 1), () -> inventory.release(sku, 1)),
        SagaStep.of("charge_card", () -> tx[0] = payments.charge(customer, 999), () -> payments.refund(tx[0])),
        SagaStep.of("ship", () -> shipping.ship(orderId, address), () -> { }))).run();
```

## Common mistakes
- Treating a timeout as a clean failure. A charge that timed out may have gone
  through, and this saga would not refund it, because it takes a failed step as
  one that had no effect. Ask the service what happened to that order id, or
  make the compensation safe to run when the action never did and run it too.
- Compensating the step that failed (it never completed).
- Compensating in forward order.
- Non-idempotent compensations (a retried refund pays twice).
