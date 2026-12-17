// Integration 3: outbox relay -> observer EventBus -> idempotent consumer.
// Each event is handled once even when the relay runs twice, a publish
// fails once, or an acknowledgement is lost after delivery.
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { OrderStore, OutboxRelay, IdempotentConsumer } from '../../microservices/outbox/outbox.js';
import { EventBus } from '../../behavioral/observer/event-bus.js';

function setup(publishWrapper = (publish) => publish) {
  const store = new OrderStore();
  const bus = new EventBus();
  const handled = [];
  const consumer = new IdempotentConsumer('billing', (event) => handled.push(event.payload.orderId));
  bus.subscribe(consumer, 'OrderPlaced');
  const relay = new OutboxRelay(store, publishWrapper((event) => bus.publish(event.type, event)));
  return { store, bus, consumer, relay, handled };
}

test('events flow from the outbox to the consumer in order, once', async () => {
  const { store, relay, handled } = setup();
  store.placeOrder({ id: 'o1', customerId: 'c1', totalCents: 100 });
  store.placeOrder({ id: 'o2', customerId: 'c2', totalCents: 200 });
  await relay.runOnce();
  await relay.runOnce(); // nothing pending: must not redeliver
  assert.deepEqual(handled, ['o1', 'o2']);
});

test('a failed publish is retried on the next run without duplicates', async () => {
  let failures = 1;
  const { store, relay, handled } = setup((publish) => (event) => {
    if (failures > 0) {
      failures -= 1;
      throw new Error('broker unavailable');
    }
    return publish(event);
  });
  store.placeOrder({ id: 'o1', customerId: 'c1', totalCents: 100 });
  store.placeOrder({ id: 'o2', customerId: 'c1', totalCents: 100 });
  const first = await relay.runOnce();
  assert.equal(first.failed, true);
  assert.deepEqual(handled, []);
  await relay.runOnce();
  assert.deepEqual(handled, ['o1', 'o2']);
});

test('lost acknowledgement causes redelivery that the consumer drops', async () => {
  let loseAck = true;
  const { store, relay, handled, consumer } = setup((publish) => (event) => {
    publish(event); // delivered...
    if (loseAck) {
      loseAck = false;
      throw new Error('ack lost'); // ...but the relay thinks it failed
    }
  });
  store.placeOrder({ id: 'o1', customerId: 'c1', totalCents: 100 });
  await relay.runOnce();
  assert.equal(store.pendingEvents().length, 1, 'still pending: relay will redeliver');
  await relay.runOnce();
  assert.deepEqual(handled, ['o1']);
  assert.equal(consumer.duplicates, 1);
  assert.equal(store.pendingEvents().length, 0);
});
