/**
 * Idempotency-Key on POST /orders, in the order service's write model: a
 * repeat, another body, another customer, two at once, a refused first try,
 * the expiry on the virtual clock and the bound.
 *
 * @author Animesh Kumar Dubey
 */

import assert from 'node:assert/strict';
import { test } from 'node:test';
import { SimClock } from '../../src/clock.js';
import { TransientError } from '../../src/consumer.js';
import { IdempotencyKeys, KeyReusedError } from '../../src/idempotency.js';
import { ValidationError } from '../../src/services.js';
import { order, simSystem } from '../helpers.js';

const DAY = 86_400_000;

test('the same key and body give the first order again and publish nothing', () => {
  const { sys } = simSystem();
  const a = sys.place(order(), { idempotencyKey: 'k-1', correlationId: 'first' });
  const b = sys.place(order(), { idempotencyKey: 'k-1', correlationId: 'second' });
  assert.equal(a.replayed, false);
  assert.equal(b.replayed, true);
  assert.equal(b.event, null);
  assert.equal(b.order, a.order);
  assert.equal(b.correlationId, 'first', 'the flow that exists is the first one');
  assert.equal(sys.services.order.orders.size, 1);
  assert.equal(sys.published().events, 1);
  assert.deepEqual([sys.services.order.stats.placed, sys.services.order.stats.replays], [1, 1]);
});

test('without a key every place is a new order', () => {
  const { sys } = simSystem();
  assert.notEqual(sys.place(order()).order.orderId, sys.place(order()).order.orderId);
  assert.equal(sys.services.order.keys.used.size, 0);
});

test('the same key with another body is refused, whichever part of the order differs', () => {
  const { sys } = simSystem();
  const { order: o } = sys.place(order(), { idempotencyKey: 'k-1' });
  const item = (x) => ({ items: [{ sku: 'pizza', qty: 2, price: 9.5, ...x }] });
  for (const other of [
    { restaurantId: 'r-2' }, { city: 'Paris' }, { promoCode: 'TEN' }, item({ sku: 'pasta' }), item({ qty: 3 }), item({ price: 9 }), { items: [...order().items, ...order().items] },
  ]) assert.throws(() => sys.place(order(other), { idempotencyKey: 'k-1' }), KeyReusedError, JSON.stringify(other));
  // Only the 20 stored characters of a promo code are equal here, not the request.
  sys.place(order({ promoCode: 'x'.repeat(20) + 'a' }), { idempotencyKey: 'k-2' });
  assert.throws(() => sys.place(order({ promoCode: 'x'.repeat(20) + 'b' }), { idempotencyKey: 'k-2' }), KeyReusedError);
  assert.equal(sys.services.order.orders.size, 2);
  assert.equal(sys.place(order(), { idempotencyKey: 'k-1' }).order.orderId, o.orderId, 'the first order still answers');
});

test('the order of the fields and unknown fields do not make another body', () => {
  const { sys } = simSystem();
  const { order: o } = sys.place(order(), { idempotencyKey: 'k-1' });
  const same = { note: 'ignored', items: [{ price: 9.5, qty: 2, sku: 'pizza' }], city: 'Berlin', restaurantId: 'r-1', customerId: 'c-1', promoCode: null };
  assert.equal(sys.place(same, { idempotencyKey: 'k-1' }).order.orderId, o.orderId);
});

test('two customers may use the same key', () => {
  const { sys } = simSystem();
  const a = sys.place(order({ customerId: 'c-1' }), { idempotencyKey: 'k-1' });
  const b = sys.place(order({ customerId: 'c-2' }), { idempotencyKey: 'k-1' });
  assert.equal(b.replayed, false);
  assert.notEqual(a.order.orderId, b.order.orderId);
});

test('a key must be 1 to 64 safe characters', () => {
  const { sys } = simSystem();
  for (const key of ['', ' ', 'a b', 'a, a', '"quoted"', 'x'.repeat(65), 'line\nbreak', 'ö', 7, null, ['k']]) {
    assert.throws(() => sys.place(order(), { idempotencyKey: key }), (err) => err instanceof ValidationError && /Idempotency-Key must be 1 to 64/.test(err.message), JSON.stringify(key));
  }
  assert.equal(sys.published().events, 0);
  assert.equal(sys.place(order(), { idempotencyKey: 'x'.repeat(64) }).replayed, false);
});

test('a refused first try does not use up its key', () => {
  const { sys } = simSystem();
  assert.throws(() => sys.place(order({ city: 'Atlantis' }), { idempotencyKey: 'k-1' }), ValidationError);
  // The log does not take the event: the order is taken back, and so nothing is remembered.
  const producer = sys.producers.order;
  const publish = producer.publish;
  producer.publish = () => {
    throw new TransientError('broker not reachable');
  };
  assert.throws(() => sys.place(order(), { idempotencyKey: 'k-1' }), TransientError);
  producer.publish = publish;
  assert.equal(sys.services.order.orders.size, 0);
  assert.equal(sys.place(order(), { idempotencyKey: 'k-1' }).replayed, false, 'the next try places the order');
  assert.equal(sys.place(order(), { idempotencyKey: 'k-1' }).replayed, true);
  assert.equal(sys.services.order.orders.size, 1);
});

test('a key is forgotten after 24 hours, and a repeat does not make it live longer', () => {
  const { clock, sys } = simSystem();
  const { order: o } = sys.place(order(), { idempotencyKey: 'k-1' });
  clock.run(DAY - 1);
  assert.equal(sys.place(order(), { idempotencyKey: 'k-1' }).order.orderId, o.orderId);
  clock.run(DAY);
  const again = sys.place(order({ city: 'Paris' }), { idempotencyKey: 'k-1' });
  assert.equal(again.replayed, false, 'the same key is a new order, with any body');
  assert.equal(sys.place(order({ city: 'Paris' }), { idempotencyKey: 'k-1' }).order.orderId, again.order.orderId, 'and is remembered again');
});

test('the memory is bounded: the oldest key goes first, and expired keys go with the next new one', () => {
  const { clock, sys } = simSystem({ idempotency: { maxKeys: 3, ttlMs: 1000 } });
  const { keys } = sys.services.order;
  for (let i = 1; i <= 4; i++) sys.place(order(), { idempotencyKey: `k-${i}` });
  assert.deepEqual([...keys.used.keys()], ['c-1/k-2', 'c-1/k-3', 'c-1/k-4']);
  assert.equal(sys.place(order(), { idempotencyKey: 'k-4' }).replayed, true);
  assert.equal(sys.place(order(), { idempotencyKey: 'k-1' }).replayed, false, 'forgotten, so it is a new order');
  clock.run(clock.now() + 1000);
  sys.place(order(), { idempotencyKey: 'k-9' });
  assert.deepEqual([...keys.used.keys()], ['c-1/k-9']);
});

test('a failed order does not push out the key of an order that exists', () => {
  const { sys } = simSystem({ idempotency: { maxKeys: 1 } });
  sys.place(order(), { idempotencyKey: 'k-1' });
  const producer = sys.producers.order;
  const publish = producer.publish;
  producer.publish = () => {
    throw new TransientError('broker not reachable');
  };
  assert.throws(() => sys.place(order(), { idempotencyKey: 'k-2' }), TransientError);
  producer.publish = publish;
  assert.equal(sys.place(order(), { idempotencyKey: 'k-1' }).replayed, true);
});

test('an expired key that is used again counts as the newest one', () => {
  const clock = new SimClock();
  const keys = new IdempotencyKeys({ clock, maxKeys: 2, ttlMs: 100 });
  keys.remember(order(), 'a', 'first a');
  clock.run(100);
  assert.equal(keys.find(order(), 'a'), null);
  keys.remember(order(), 'a', 'second a');
  keys.remember(order(), 'b', 'b');
  assert.deepEqual([keys.find(order(), 'a'), keys.find(order(), 'b')], ['second a', 'b']);
});
