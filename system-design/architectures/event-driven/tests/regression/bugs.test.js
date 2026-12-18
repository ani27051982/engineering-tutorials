/**
 * Named regressions: each test reproduces a bug that event-driven systems
 * really ship (the name says which), shows the naive version going wrong
 * where that is cheap to show, and proves the lesson's code does not.
 *
 * @author Animesh Kumar Dubey
 */

import assert from 'node:assert/strict';
import { test } from 'node:test';
import { EventBus } from '../../src/bus.js';
import { mulberry32, SimClock } from '../../src/clock.js';
import { backoffMs, ConsumerInstance, TransientError } from '../../src/consumer.js';
import { FLOW, makeEvent } from '../../src/events.js';
import { AnalyticsProjection, NaiveView, OrderView } from '../../src/projections.js';
import { catalogueRegistry, IncompatibleSchemaError, ORDER_PLACED } from '../../src/schema.js';
import { busWorld, order, placeMany, simSystem } from '../helpers.js';

const terminal = (sys) => [...sys.view.orders.values()].filter((o) => o.status === 'DELIVERED' || o.status === 'CANCELLED').length;

test('bug_redelivered_event_double_counts_revenue: a crash before the commit replays a batch, analytics counts it once', () => {
  const { clock, sys, run } = simSystem({ sessionTimeoutMs: 500, instances: { analytics: 2 } });
  // The naive counter sees exactly what the analytics consumer is given, redeliveries included.
  const naive = new AnalyticsProjection({ details: (e) => sys.readers.analytics.read(e), dedupe: false });
  const apply = sys.analytics.apply.bind(sys.analytics);
  sys.analytics.apply = (e) => {
    naive.apply(e);
    return apply(e);
  };
  sys.consumers.analytics[0].crash({ afterEffects: true });
  placeMany(clock, sys, 200, 1);
  run();
  assert.ok(sys.analytics.stats.duplicates > 0, 'the crash caused redeliveries');
  assert.equal(sys.analytics.snapshot().orders, 200);
  assert.ok(naive.snapshot().orders > 200, `the naive counter says ${naive.snapshot().orders} orders`);
  assert.deepEqual(sys.rebuildAnalytics().snapshot, sys.analytics.snapshot());
});

test('bug_poison_event_blocks_partition_forever: one bad OrderPlaced stops its partition without a DLQ', () => {
  for (const dlq of [false, true]) {
    const { clock, sys, run } = simSystem({ dlq, partitions: 1, retry: { baseMs: 10, capMs: 200, maxAttempts: 3 } });
    sys.place(order(), { poison: true });
    placeMany(clock, sys, 50, 1);
    run(10_000);
    if (dlq) {
      assert.equal(terminal(sys), 50, 'every good order finished');
      assert.ok(sys.dlqCount() >= 1);
      assert.equal(sys.lag('payment'), 0);
    } else {
      assert.equal(terminal(sys), 0, 'nothing behind the poison event moved');
      assert.ok(sys.lag('payment') >= 50);
    }
  }
});

test('bug_late_event_moves_status_backwards: version checks keep the view monotonic', () => {
  const ev = FLOW.map((type, i) => makeEvent({ id: `e${i}`, type, key: 'ord-1', correlationId: 'f', producer: 't', orderVersion: i + 1, data: { orderId: 'ord-1' } }));
  const arrival = [ev[0], ev[1], ev[2], ev[3], ev[5], ev[4], ev[2]];
  const naive = new NaiveView();
  const view = new OrderView({ clock: new SimClock(), details: (e) => e.data });
  const seen = [];
  for (const e of arrival) {
    naive.apply(e);
    view.apply(e);
    seen.push(view.get('ord-1').version);
  }
  assert.equal(naive.get('ord-1').status, 'ACCEPTED', 'the naive view ends on a stale status');
  assert.ok(naive.stats.regressions >= 2);
  assert.equal(view.get('ord-1').status, 'DELIVERED');
  for (let i = 1; i < seen.length; i++) assert.ok(seen[i] >= seen[i - 1], 'the version never goes down');
});

test('bug_zombie_consumer_commits_after_rebalance: a commit from an old generation is refused', () => {
  const w = busWorld({ partitions: 2, members: 1, costOf: () => 100 });
  for (let i = 0; i < 4; i++) w.publish(`k-${i}`);
  w.clock.run(50); // m-1 is halfway through its batch
  w.make('m-2').start(); // rebalance while m-1 still works
  w.run(5000);
  assert.ok(w.group.stats.fenced >= 1, 'the stale commit was fenced');
  assert.equal(w.group.lag(), 0);
  assert.equal(new Set(w.seen.map((s) => s.id)).size, 4, 'nothing lost');
  for (const [key, off] of w.group.committed) assert.equal(off, w.bus.endOffset('t', Number(key.split('/')[1])));
});

test('bug_breaking_schema_registered_and_consumers_crash: the registry refuses it, and without the check orders get stuck', () => {
  const r = catalogueRegistry('state', { orderPlacedVersions: 2 });
  assert.throws(() => r.register('OrderPlaced', ORDER_PLACED.v3Breaking), IncompatibleSchemaError);
  const { clock, sys, run } = simSystem({ validateAtProducer: false, retry: { baseMs: 10, capMs: 100, maxAttempts: 2 } });
  sys.services.order.writeVersion = 3;
  sys.services.order.breaking = true;
  placeMany(clock, sys, 20, 1);
  run();
  assert.equal(terminal(sys), 0);
  assert.ok(sys.dlqCount() >= 20);
  // With the registry in the path, a producer that tries to write v3 without `total` is refused before anything is published.
  const guarded = simSystem();
  const bad = guarded.sys.services.order.dataFor({ ...order(), orderId: 'ord-x', total: 19, currency: 'EUR', promoCode: null, totalCents: 1900 }, 3);
  delete bad.total;
  const event = makeEvent({ id: 'e-x', type: 'OrderPlaced', version: 3, key: 'ord-x', correlationId: 'x', producer: 'order', orderVersion: 1, data: bad });
  assert.throws(() => guarded.sys.producers.order.publish(event), /missing required field "total"/);
  assert.equal(guarded.sys.published().events, 0);
});

test('bug_v1_event_defaults_to_wrong_currency_without_upcaster: London v1 orders counted as EUR', () => {
  const london = () => order({ city: 'London', items: [{ sku: 'x', qty: 1, price: 10 }] });
  const withUp = simSystem({ writeVersion: 1 });
  const without = simSystem({ writeVersion: 1, upcasting: false });
  for (const s of [withUp, without]) {
    placeMany(s.clock, s.sys, 10, 1, london);
    s.run();
  }
  assert.deepEqual(withUp.sys.analytics.snapshot().valueCents, { EUR: 0, GBP: 10_000 });
  assert.deepEqual(without.sys.analytics.snapshot().valueCents, { EUR: 10_000, GBP: 0 });
});

test('bug_repartition_breaks_per_key_order: after adding partitions, events of one key arrive out of order', () => {
  const clock = new SimClock();
  const bus = new EventBus({ clock });
  bus.createTopic('orders', 4);
  const g = bus.group('view');
  g.subscribe(['orders']);
  const naive = new NaiveView();
  const view = new OrderView({ clock, details: (e) => e.data });
  const c = new ConsumerInstance({ bus, group: g, id: 'v-1', clock, maxBatch: 1, handle: (e) => {
    naive.apply(e);
    view.apply(e);
  } }).start();
  c.pause();
  const keys = Array.from({ length: 40 }, (_, i) => `ord-${i}`);
  const publish = (k, i) => bus.publish('orders', k, makeEvent({ id: `${k}-${i}`, type: FLOW[i], key: k, correlationId: k, producer: 't', orderVersion: i + 1, data: { orderId: k } }));
  for (const k of keys) for (let i = 0; i < 3; i++) publish(k, i);
  bus.addPartitions('orders', 8);
  for (const k of keys) for (let i = 3; i < 6; i++) publish(k, i);
  c.resume();
  clock.run(10_000);
  assert.ok(naive.stats.regressions > 0, 'the naive view saw events out of order');
  assert.ok(view.stats.parked > 0);
  for (const k of keys) assert.equal(view.get(k).status, 'DELIVERED');
});

test('bug_duplicate_payment_charged_twice: the same OrderPlaced delivered twice charges once', () => {
  const { sys, run } = simSystem({ producerDuplicateRate: 1 });
  sys.place(order());
  run();
  const pay = sys.services.payment;
  assert.equal(pay.payments.size, 1);
  assert.equal(pay.stats.handled, 1);
  assert.ok(pay.stats.duplicates >= 1);
  const paymentEvents = sys.bus.read('payments', 0, 0, Infinity).length + [1, 2, 3, 4, 5, 6, 7].reduce((a, p) => a + sys.bus.read('payments', p, 0, Infinity).length, 0);
  assert.equal(paymentEvents, 2, 'one PaymentAuthorized, written twice by the producer retry, never a second charge');
});

test('bug_payment_before_order_copy_lost_in_kitchen: a payment that beats its order is parked, not dropped', () => {
  const { sys, run } = simSystem();
  for (const c of sys.consumers.kitchen) c.pause();
  sys.place(order());
  run();
  const find = (topic) => [0, 1, 2, 3, 4, 5, 6, 7].flatMap((p) => sys.bus.read(topic, p, 0, Infinity)).map((r) => r.event);
  const placed = find('orders').find((e) => e.type === 'OrderPlaced');
  const paid = find('payments').find((e) => e.type === 'PaymentAuthorized');
  const kitchen = sys.services.kitchen;
  kitchen.handle(paid);
  assert.equal(kitchen.stats.parked, 1);
  assert.equal(find('kitchen').length, 0);
  kitchen.handle(placed);
  assert.deepEqual(find('kitchen').map((e) => e.type), ['OrderAccepted', 'FoodReady']);
  kitchen.handle(paid);
  assert.equal(find('kitchen').length, 2, 'and a redelivered payment does not cook twice');
});

test('bug_transient_outage_dead_letters_good_events: a dependency outage is retried, never dead-lettered', () => {
  let down = true;
  const w = busWorld({ partitions: 1, retry: { baseMs: 10, capMs: 100, maxAttempts: 2 }, handle: () => {
    if (down) throw new TransientError('dependency down');
  } });
  for (let i = 0; i < 5; i++) w.publish(`k-${i}`);
  w.run(2000);
  assert.equal(w.consumers[0].stats.deadLettered, 0);
  down = false;
  w.run(2000);
  assert.equal(w.seen.length, 5);
});

test('bug_retry_without_jitter_synchronises_consumers: equal jitter spreads retries apart', () => {
  const rand = mulberry32(1);
  const firstRetry = Array.from({ length: 100 }, () => backoffMs(3, { baseMs: 50, capMs: 2000 }, rand));
  const distinct = new Set(firstRetry.map((x) => Math.round(x))).size;
  assert.ok(distinct > 50, `${distinct} distinct retry times of 100`);
  assert.ok(Math.min(...firstRetry) >= 100 && Math.max(...firstRetry) <= 200);
});
