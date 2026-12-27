# Transactional Outbox (R)

**What it is.** A service that changes its data *and* must announce the change writes the
event to an **outbox** table in the *same local transaction* as the data. A separate
**relay** publishes pending outbox rows in order and marks them sent. Consumers are
**idempotent**: they remember processed event ids and ignore duplicates.

Why: "write to the database, then publish to the broker" is two systems. If the publish
fails after the commit, the event is lost; if you publish first and the commit fails, you
announced something that never happened. The outbox makes the write atomic and the
delivery retryable.

## Guarantees in this implementation

* `save_order_with_event()` writes the order and its event atomically: if either write
  fails, both are rolled back (snapshot and restore of copy-on-write R lists).
* The relay publishes oldest first and **stops at the first failure**, leaving that event
  and later ones pending, so order is preserved.
* Delivery is at-least-once (publish may succeed and the ack be lost), so
  `IdempotentConsumer` de-duplicates by event id. It records an id only after its handler
  succeeds, so a failed handling can be redelivered.

## Trade-offs

| Pros | Cons |
|---|---|
| No lost or phantom events | Events arrive with some delay (relay polling) |
| Works with any broker | Consumers must be idempotent |
| Ordering per outbox | Outbox table needs cleanup of sent rows |

## API

| Name | Purpose |
|---|---|
| `OutboxStore$new()`: `transaction(fn)`, `save_order_with_event(order_id, order, topic)`, `write_order()`, `append_event()`, `pending_events()`, `mark_sent(id)`, `get_order()`, `order_count()`, `all_events()`, `fail_next_write(table)` | Store; injected failure → `store_write_error`; an order id saved twice → `duplicate_order_error` |
| `OutboxRelay$new(store, publish)`: `run_once()` | Returns `list(published, failed, error)` |
| `IdempotentConsumer$new(handler)`: `handle(event)`, `processed_ids()`, `duplicate_count()` | De-duplicating consumer |

## Usage

```r
store <- OutboxStore$new()
store$save_order_with_event("o1", list(total = 500))
bus <- EventBus$new()
consumer <- IdempotentConsumer$new(function(e) message("ship ", e$payload$order_id))
bus$subscribe("shipping", "order.created", function(e, topic) consumer$handle(e))
OutboxRelay$new(store, function(e) bus$publish(e$topic, e))$run_once()
```

## Common mistakes

* Publishing directly inside the business transaction (dual write).
* Skipping a failed event and publishing later ones (out-of-order delivery).
* Marking an event processed before the consumer's work succeeded.

## How to run

`outbox.R` ends with a demo that exercises this lesson and prints each step; it sits in
an `if (sys.nframe() == 0L)` block, so it runs only when the file is executed as a
script, never when `load_all.R` or the tests source it:

```bash
cd designpatterns/r
Rscript microservices/outbox/outbox.R
```
