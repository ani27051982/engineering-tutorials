// Unit tests: microservices/outbox
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { OrderStore, OutboxRelay, IdempotentConsumer, WriteFailedError } from '../../microservices/outbox/outbox.js';

const order = (id) => ({ id, customerId: 'c1', totalCents: 1000 });

test('placing an order writes the order and a pending event', () => {
  const store = new OrderStore();
  const event = store.placeOrder(order('o1'));
  assert.equal(event.id, 'evt-1');
  assert.equal(event.type, 'OrderPlaced');
  assert.deepEqual(event.payload, { orderId: 'o1', customerId: 'c1', totalCents: 1000 });
  assert.equal(store.getOrder('o1').id, 'o1');
  assert.equal(store.pendingEvents().length, 1);
});

test('a failing event write rolls back the order too', () => {
  const store = new OrderStore({
    faultInjector: (op) => {
      if (op === 'appendEvent') throw new WriteFailedError(op);
    },
  });
  assert.throws(() => store.placeOrder(order('o1')), WriteFailedError);
  assert.equal(store.orderCount, 0);
  assert.equal(store.allEvents().length, 0);
});

test('a failing order write leaves no event', () => {
  const store = new OrderStore({
    faultInjector: (op) => {
      if (op === 'saveOrder') throw new WriteFailedError(op);
    },
  });
  assert.throws(() => store.placeOrder(order('o1')));
  assert.equal(store.allEvents().length, 0);
});

test('rolled back transactions do not burn event ids', () => {
  let failNext = true;
  const store = new OrderStore({
    faultInjector: (op) => {
      if (op === 'appendEvent' && failNext) {
        failNext = false;
        throw new WriteFailedError(op);
      }
    },
  });
  assert.throws(() => store.placeOrder(order('o1')));
  assert.equal(store.placeOrder(order('o1')).id, 'evt-1');
});

test('duplicate order ids are rejected atomically', () => {
  const store = new OrderStore();
  store.placeOrder(order('o1'));
  assert.throws(() => store.placeOrder(order('o1')), /duplicate/);
  assert.equal(store.allEvents().length, 1);
});

test('relay publishes in order and marks events sent', async () => {
  const store = new OrderStore();
  store.placeOrder(order('o1'));
  store.placeOrder(order('o2'));
  const published = [];
  const relay = new OutboxRelay(store, (e) => published.push(e.id));
  assert.deepEqual(await relay.runOnce(), { published: 2, failed: false });
  assert.deepEqual(published, ['evt-1', 'evt-2']);
  assert.equal(store.pendingEvents().length, 0);
  assert.deepEqual(await relay.runOnce(), { published: 0, failed: false });
});

test('publish failure leaves the event pending and stops the pass', async () => {
  const store = new OrderStore();
  store.placeOrder(order('o1'));
  store.placeOrder(order('o2'));
  let fail = true;
  const published = [];
  const relay = new OutboxRelay(store, async (e) => {
    if (fail) throw new Error('broker down');
    published.push(e.id);
  });
  const first = await relay.runOnce();
  assert.equal(first.failed, true);
  assert.equal(first.published, 0);
  assert.deepEqual(store.pendingEvents().map((e) => e.id), ['evt-1', 'evt-2']);
  fail = false;
  await relay.runOnce();
  assert.deepEqual(published, ['evt-1', 'evt-2']);
  assert.equal(store.allEvents()[0].attempts, 2);
});

test('idempotent consumer handles each id once', () => {
  const handled = [];
  const consumer = new IdempotentConsumer('billing', (e) => handled.push(e.id));
  assert.equal(consumer.handle({ id: 'evt-1' }), true);
  assert.equal(consumer.handle({ id: 'evt-1' }), false);
  consumer.update('OrderPlaced', { id: 'evt-2' });
  assert.deepEqual(handled, ['evt-1', 'evt-2']);
  assert.equal(consumer.duplicates, 1);
});

test('a handler failure does not mark the id as seen', () => {
  let fail = true;
  const consumer = new IdempotentConsumer('c', () => {
    if (fail) throw new Error('db down');
  });
  assert.throws(() => consumer.handle({ id: 'evt-1' }));
  fail = false;
  assert.equal(consumer.handle({ id: 'evt-1' }), true);
});
