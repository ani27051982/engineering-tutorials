# Transactional Outbox (Node.js)

**What it is.** Save the business change *and* the event announcing it in the
same database transaction (the event goes into an `outbox` table). A relay
later publishes pending events in order and marks them sent.

**Why.** "Write to the DB, then publish to the broker" is two operations. A
crash between them loses the event, or announces an order that was never
saved. With the outbox, both writes commit or neither does.

**Delivery is at least once.** The relay can publish and then crash (or lose
the acknowledgement) before marking the event sent, so the event is
published again. Consumers must therefore be idempotent:
`IdempotentConsumer` drops event ids it has already handled.

## Parts

| Class | Role |
|---|---|
| `OrderStore` | in-memory DB; `transaction(work)` rolls back on error (`work` is synchronous: a promise it returns is not awaited); `placeOrder(order)` saves order + `OrderPlaced` event atomically; `faultInjector` simulates failing writes |
| `OutboxRelay(store, publish)` | `runOnce()` publishes pending events in sequence order; on a publish failure it stops (to keep order) and leaves the event `PENDING` |
| `IdempotentConsumer(name, handler)` | `handle(event)` once per id; also an observer (`update(topic, event)`) for the `EventBus` |

## Trade-offs

- **Pro:** no lost or phantom events, without distributed transactions.
- **Con:** extra table and a relay process; events are delayed by the relay's
  polling interval; consumers must de-duplicate.

## Usage

```js
const store = new OrderStore();
store.placeOrder({ id: 'o1', customerId: 'c1', totalCents: 1000 });
const bus = new EventBus();
bus.subscribe(new IdempotentConsumer('billing', (e) => bill(e.payload)), 'OrderPlaced');
await new OutboxRelay(store, (e) => bus.publish(e.type, e)).runOnce();
```

## Common mistakes

- Publishing inside the transaction (the broker cannot be rolled back).
- Skipping a failed event and publishing later ones (breaks ordering).
- Marking an id as seen *before* the handler succeeded, so a failed handling
  is never retried.

## How to run

`outbox.js` ends with a `main()` that demonstrates the pattern step by step;
run the file directly from the language folder (importing it does not run the
demo):

```bash
cd designpatterns/nodejs
node microservices/outbox/outbox.js
```
