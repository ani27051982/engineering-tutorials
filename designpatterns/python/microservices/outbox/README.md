# Transactional Outbox

**Save state and the event announcing it in one local transaction; publish later.**

```text
OrderService --(one transaction)--> orders table + outbox table
OutboxRelay  --reads pending, in order--> publisher --> consumers
IdempotentConsumer drops event ids it has already processed
```

## The problem it solves

"Save the order, then publish `order.placed`" touches two systems. A crash in
between either loses the event (saved, never announced) or announces a phantom
(published, then the save failed). The outbox turns the publish into a row in
the *same* database transaction as the order.

## Rules in this tutorial

- `InMemoryStore.transaction()` works on a deep copy of the tables and swaps it
  in on success, so a failure anywhere in the block rolls back **both** the
  order and the event. (A real database does this with its own transactions;
  the copy is O(size of store) and only for teaching.)
- `OutboxRelay.run_once()` publishes pending events oldest first and marks each
  sent after a successful publish. On the first publish failure it **stops**,
  leaving that event and all later ones pending, so order is preserved.
- A crash between "published" and "marked sent" means the event is published
  again later: delivery is **at least once**.
- `IdempotentConsumer` remembers processed event ids and ignores repeats. It
  records the id only after its handler succeeds.

## When to use

- A service must change its data and notify others reliably, without
  distributed transactions.

## Trade-offs

- Pro: no lost events, no phantom events, ordering per outbox.
- Con: consumers must be idempotent; events arrive with some delay; the outbox
  table must be cleaned up eventually.
- Alternative: change data capture (reading the database log) instead of a
  polling relay.

## API

| Member | Meaning |
|---|---|
| `InMemoryStore` | `transaction()` (context manager yielding `Transaction`), `get_order`, `order_count`, `all_events`, `pending_events`, `mark_sent` |
| `Transaction` | `save_order(order)`, `append_event(event)`; duplicates -> `DuplicateKeyError` |
| `OrderService(store, event_ids=None)` | `place_order(order_id, customer, amount_cents) -> OutboxEvent` |
| `OutboxRelay(store, publish)` | `run_once() -> int` published |
| `IdempotentConsumer(handler)` | `handle(event) -> bool`; `duplicates` counter |
| `Order`, `OutboxEvent(event_id, topic, payload)` | Frozen dataclasses |

## Usage

```python
from microservices.outbox import IdempotentConsumer, InMemoryStore, OrderService, OutboxRelay

store = InMemoryStore()
OrderService(store).place_order("o1", "ann", 500)
seen: list[str] = []
consumer = IdempotentConsumer(lambda event: seen.append(event.event_id))
relay = OutboxRelay(store, consumer.handle)
assert relay.run_once() == 1 and relay.run_once() == 0
assert seen == ["evt-1"]
```

## Common mistakes

- Publishing directly inside the request handler "as well", reintroducing the
  dual-write problem.
- Skipping a failed event and publishing later ones (out-of-order delivery).
- Marking an event sent *before* publishing it (a crash then loses it).
- Assuming exactly-once delivery and writing non-idempotent consumers.

## How to run

The `main()` at the end of [outbox.py](outbox.py) is a runnable demo (order and
event saved in one transaction, a relay that survives a broker outage, an
idempotent consumer); run it from the language folder:

```bash
cd designpatterns/python
python3 -m microservices.outbox.outbox
```
