# Transactional Outbox (Rust)

**Concept.** Save a business change and the event announcing it **in the same
local transaction** (an `outbox` table next to `orders`). A relay later
publishes pending events in order and marks them sent. Because a publish can
succeed while its acknowledgement is lost, delivery is *at least once*, so
consumers de-duplicate by event id.

Pieces:

* `OutboxStore`: orders + outbox tables; `transaction` is all-or-nothing
  (writes go to a copy of the tables, swapped in only on success).
* `OutboxRelay::run_once`: publishes pending events oldest first; on the
  first failure it stops and leaves that event (and later ones) pending.
* `IdempotentConsumer`: processes each event id once.

**When to use.** A service must update its database and notify others
reliably, without a distributed transaction between the DB and the broker.

## Trade-offs

* Pro: no lost events and no events for rolled-back changes.
* Con: delivery is delayed by the relay interval; duplicates are possible, so
  every consumer must be idempotent; the outbox table needs cleanup.
* Stopping at the first failure keeps ordering but lets one poison event block the rest (real systems add a dead-letter path).

## API

| Item | Meaning |
|---|---|
| `OutboxStore::{new, transaction, place_order, order, order_count, pending_events, event_status, event_count, mark_sent, set_fail_event_writes}` | store |
| `Transaction::{insert_order, append_event}` | writes inside a transaction |
| `OrderRecord`, `OutboxEvent { id, topic, aggregate_id, payload }`, `EventStatus` | rows |
| `trait EventPublisher` (any `FnMut(&OutboxEvent) -> Result<(), PublishError>`) | where events go |
| `OutboxRelay::{new, run_once, total_published}`, `RelayReport { published, failed }` | relay |
| `IdempotentConsumer::{new, handle, processed, duplicates}` | consumer |

## Usage

```rust
use designpatterns::microservices::outbox::*;

let mut store = OutboxStore::new();
store.place_order(OrderRecord::new("o1", "ann", 1_000))?;
let mut consumer = IdempotentConsumer::new();
OutboxRelay::new().run_once(&mut store, &mut |e: &OutboxEvent| {
    consumer.handle(e);
    Ok(())
});
```

## Common mistakes

* Publishing to the broker inside the database transaction (or before commit).
* Marking an event sent before the publish is acknowledged.
* Skipping a failed event and publishing later ones (consumers see events out of order).
* Consumers that are not idempotent.

## How to run

Run this lesson's demo, which builds the pattern on a small example and
prints each step, from the Rust folder:

```bash
cd designpatterns/rust
cargo run --example microservices_outbox
```

Rust can't put `main` in a library file, so the demo is
[`demo.rs`](demo.rs) next to the lesson, registered as an `[[example]]`
in `Cargo.toml`.
