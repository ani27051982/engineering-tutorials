# Saga, orchestrated (Rust)

**Concept.** A business transaction across services as a sequence of local
steps, each with an action and a compensation. The orchestrator runs actions
in order; on the first failure it runs the compensations of the steps that
already succeeded, in **reverse** order. The failed step is not compensated.

Log format (`fixtures/regression/saga.json`): `do:<step>`, `fail:<step>`,
`undo:<step>`; status `COMPLETED` or `COMPENSATED`.

**When to use.** Several services each own their data and a distributed
(two-phase) transaction is not available or too costly: order → payment → shipping.

## Trade-offs

* Pro: no distributed locks; each step is a normal local transaction.
* Con: no isolation (others can see intermediate states); compensations must
  be written and must themselves be reliable and idempotent; "undo" is
  semantic (a refund), not a rollback.
* Orchestration (this module) keeps the flow in one place; choreography
  (services reacting to each other's events) avoids a coordinator but hides the flow.
* Steps are closures with a lifetime `'a`, so they can borrow local state.

## API

| Item | Meaning |
|---|---|
| `Saga::new().step(name, action, compensation)` | build; `action: FnMut() -> Result<(), String>`, `compensation: FnMut()` |
| `run(&mut self) -> SagaOutcome` | execute |
| `SagaOutcome { status, log, failure: Option<(step, error)> }` | result |
| `SagaStatus::{Completed, Compensated}` | `as_str()` gives the fixture names |

## Usage

```rust
use designpatterns::microservices::saga::{Saga, SagaStatus};

let outcome = Saga::new()
    .step("reserve_stock", || reserve(), || release())
    .step("charge_card", || charge(), || refund())
    .step("ship", || ship(), || {})
    .run();
if outcome.status == SagaStatus::Compensated { /* tell the customer */ }
```

## Common mistakes

* Treating a timeout as a clean failure. A charge that timed out may have gone
  through, and this saga would not refund it, because it takes a failed step as
  one that had no effect. Ask the service what happened to that order id, or
  make the compensation safe to run when the action never did and run it too.
* Compensating the step that failed (it never happened).
* Compensating in forward order.
* Compensations that can fail silently; production sagas persist progress and retry them.

## How to run

Run this lesson's demo, which builds the pattern on a small example and
prints each step, from the Rust folder:

```bash
cd designpatterns/rust
cargo run --example microservices_saga
```

Rust can't put `main` in a library file, so the demo is
[`demo.rs`](demo.rs) next to the lesson, registered as an `[[example]]`
in `Cargo.toml`.
