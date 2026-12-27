# Saga (orchestrated) (Node.js)

**What it is.** A business transaction across several services as a list of
steps, each with a compensating action. If a step fails, the orchestrator
runs the compensations of the completed steps, newest first.

Log format (matches `fixtures/regression/saga.json`): `do:x` for a completed
step, `fail:x` for the failing step, `undo:x` per compensation. Status is
`COMPLETED` or `COMPENSATED`. The failing step is not compensated: its action
must leave nothing behind when it throws.

**When to use it.** Services own their own databases, so one ACID transaction
across them is impossible, but the business still needs "all or nothing".

## Trade-offs

- **Pro:** no distributed locks; each service stays autonomous.
- **Con:** only *semantic* rollback: other readers may see intermediate
  states (stock reserved, then released).
- **Con:** compensations can fail too. This implementation logs
  `undo-failed:x`, keeps compensating the rest and returns
  `COMPENSATION_FAILED` so a person or a retry job can follow up.
- Orchestration (one coordinator, used here) is easier to follow than
  choreography (services reacting to each other's events), at the cost of a
  central component.

## API

| Member | Description |
|---|---|
| `new Saga([{ name, action(ctx), compensate(ctx) }, ...])` | names must be unique |
| `saga.run(ctx)` | `Promise<{ status, log, error? }>`; never rejects for step failures |
| `SagaStatus` | `COMPLETED`, `COMPENSATED`, `COMPENSATION_FAILED` |

## Usage

```js
const saga = new Saga([
  { name: 'reserve_stock', action: (c) => inventory.reserve(c.sku, c.qty), compensate: (c) => inventory.release(c.sku, c.qty) },
  { name: 'charge_card', action: (c) => { c.paymentId = payment.charge(c.customer, c.total); }, compensate: (c) => payment.refund(c.paymentId) },
]);
const { status, log } = await saga.run({ sku: 'A1', qty: 1, customer: 'c1', total: 500 });
```

## Common mistakes

- Treating a timeout as a clean failure. A charge that timed out may have gone
  through, and this saga would not refund it, because it takes a failed step as
  one that had no effect. Ask the service what happened to that order id, or
  make the compensation safe to run when the action never did and run it too.
- Keeping the progress only in memory, as this small version does: if the
  orchestrator crashes half-way, nobody runs the compensations. Real
  orchestrators store each step before they run it and continue from there.
- Compensating in forward order.
- Stopping at the first failed compensation.
- Non-idempotent compensations (they may be retried).

## How to run

`saga.js` ends with a `main()` that demonstrates the pattern step by step;
run the file directly from the language folder (importing it does not run the
demo):

```bash
cd designpatterns/nodejs
node microservices/saga/saga.js
```
