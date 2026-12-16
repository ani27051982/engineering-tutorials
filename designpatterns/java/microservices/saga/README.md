# Saga (orchestrated)

Package `microservices.saga` · tests: `tests/unit/microservices/saga/`, plus the integration and regression suites.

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
| `SagaOrchestrator(steps).run()` | returns `SagaResult(status, log)` |
| `SagaStatus` | `COMPLETED`, `COMPENSATED`, `COMPENSATION_FAILED` |

## Usage
```java
SagaResult r = new SagaOrchestrator(List.of(
        SagaStep.of("reserve_stock", () -> inventory.reserve(sku, 1), () -> inventory.release(sku, 1)),
        SagaStep.of("charge_card", () -> tx[0] = payments.charge(customer, 999), () -> payments.refund(tx[0])),
        SagaStep.of("ship", () -> shipping.ship(orderId, address), () -> { }))).run();
```

## Common mistakes
- Compensating the step that failed (it never completed).
- Compensating in forward order.
- Non-idempotent compensations (a retried refund pays twice).
