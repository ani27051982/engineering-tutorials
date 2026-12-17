# Transactional Outbox

Package `microservices.outbox` · tests: `tests/unit/microservices/outbox/`, plus the integration and regression suites.

## How to run

`OutboxRelay.java` has a `main` that runs this lesson on a small example and prints one line per step: the order row and its `order.created` event are written in one local transaction (a failed write leaves neither), a relay publishes pending events afterwards, a failed publish keeps the event for the next run, and a lost acknowledgement causes a second delivery that the idempotent consumer skips.
Run it from the language folder:

```bash
cd designpatterns/java
make run CLASS=microservices.outbox.OutboxRelay
# or without make:
mvn -q compile && java -cp target/classes microservices.outbox.OutboxRelay
```

## Concept
Saves a business change and the event describing it in the same transaction, then a relay publishes pending events. `OrderStore.saveOrder` writes the order and appends `order.created` atomically (a failing write rolls both back); `OutboxRelay.runOnce` publishes in order and marks events sent, stopping at the first failure; `IdempotentConsumer` de-duplicates by event id.

## When to use it
- A service must update its database *and* notify others, and losing either side is unacceptable ("dual write" problem).
- You have a message broker but no distributed transaction across database and broker.

## Trade-offs
| Pro | Con |
|---|---|
| No lost or phantom events | Delivery is at-least-once: consumers must de-duplicate |
| Uses the local database transaction only | Extra table and a relay process to run |
| Events published in commit order | Publishing lag (polling interval) |

Why stop at the first failure? Skipping a failed event and publishing later ones would deliver events out of order. Why can duplicates happen? If the relay publishes but crashes (or loses the broker's ack) before marking the event sent, it publishes it again next run. The integration tests show both the failure and the duplicate being absorbed by `IdempotentConsumer`.

## API
| Member | Meaning |
|---|---|
| `OrderStore.saveOrder(OrderRecord)` | returns the `OutboxEvent`; `StoreWriteException` rolls back both writes |
| `failNextOrderWrite()`, `failNextOutboxWrite()` | failure injection for tests |
| `pendingEvents()`, `markSent(id)`, `findOrder(id)`, `orderCount()`, `outboxSize()` | |
| `OutboxRelay(store, EventPublisher).runOnce()` | number published this run |
| `IdempotentConsumer(handler).accept(event)` | false for a duplicate; `duplicatesSkipped()` |

## Usage
```java
OrderStore store = new OrderStore();
store.saveOrder(new OrderRecord("o1", "ann", 1999));
EventBus<OutboxEvent> bus = new EventBus<>();
IdempotentConsumer billing = new IdempotentConsumer(e -> invoice(e.aggregateId()));
bus.subscribe((topic, e) -> billing.accept(e), "order.created");
new OutboxRelay(store, e -> bus.publish(e.type(), e)).runOnce();
```

## Common mistakes
- Publishing to the broker inside the database transaction (the broker call is not rolled back).
- Marking an event sent before publishing it (a crash then loses it).
- Recording the event id as processed before the handler succeeds.
