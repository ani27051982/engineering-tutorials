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
import { reconstructFlow } from '../../src/tracing.js';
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
  assert.equal(sys.rebuildAnalytics().matchesLive, true);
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

test('bug_failed_publish_after_the_charge_loses_the_order: the retry publishes the missing event and does not charge again', () => {
  for (const [flow, producer, type] of [
    ['choreography', 'payment', 'PaymentAuthorized'], ['choreography', 'kitchen', 'OrderAccepted'], ['choreography', 'kitchen', 'FoodReady'],
    ['choreography', 'dispatch', 'CourierAssigned'], ['choreography', 'dispatch', 'OrderDelivered'],
    ['orchestration', 'orchestrator', 'AuthorizePayment'], ['orchestration', 'orchestrator', 'AssignCourier'],
  ]) {
    const { sys, run } = simSystem({ flow });
    const p = sys.producers[producer];
    const publish = p.publish.bind(p);
    let failures = 1;
    p.publish = (event, o) => {
      if (event.type === type && failures-- > 0) throw new TransientError('broker not reachable');
      return publish(event, o);
    };
    const { order: o } = sys.place(order());
    run();
    assert.equal(sys.view.get(o.orderId).status, 'DELIVERED', `${flow}: ${type} published by the retry`);
    assert.equal(sys.services.payment.stats.authorized, 1, 'charged once');
    const published = sys.published();
    assert.equal(published.events, 6, `${flow}: ${type}: every event once, nothing published twice`);
    assert.equal(published.commands, flow === 'orchestration' ? 3 : 0);
    assert.equal(sys.dlqCount(), 0);
  }
});

test('bug_failed_publish_of_a_cancellation_leaves_the_order_open: the order service publishes OrderCancelled on the retry', () => {
  const { sys, run } = simSystem({ failPermille: 1000 });
  const p = sys.producers.order;
  const publish = p.publish.bind(p);
  let failures = 1;
  p.publish = (event, o) => {
    if (event.type === 'OrderCancelled' && failures-- > 0) throw new TransientError('broker not reachable');
    return publish(event, o);
  };
  const { order: o } = sys.place(order());
  run();
  assert.equal(sys.view.get(o.orderId).status, 'CANCELLED');
});

test('bug_refused_order_event_leaves_a_ghost_order: when OrderPlaced cannot be published, the order is not kept', () => {
  const { sys } = simSystem();
  sys.producers.order.publish = () => {
    throw new TransientError('broker not reachable');
  };
  assert.throws(() => sys.place(order()), TransientError);
  assert.equal(sys.services.order.orders.size, 0, 'the client saw an error, so no order may show up in the write model');
});

test('bug_same_push_twice_when_the_retry_has_a_new_event_id: notification dedupes by order and event type', () => {
  const { sys } = simSystem();
  const delivered = (id) => makeEvent({ id, type: 'OrderDelivered', key: 'ord-1', correlationId: 'c', producer: 'dispatch', orderVersion: 6, data: { orderId: 'ord-1', courierId: 'courier-1', customerId: 'c-1' } });
  const n = sys.services.notification;
  n.handle(delivered('evt-a'));
  n.handle(delivered('evt-a'));
  n.handle(delivered('evt-b'));
  assert.equal(n.stats.pushes, 1);
  assert.equal(n.stats.duplicates, 2);
});

test('bug_rebalance_counts_lost_records_twice_or_not_at_all: every record lost to retention is counted once', () => {
  // A member that has read past the gap but not committed yet, and then a rebalance.
  const w = busWorld({ partitions: 1, retentionRecords: 5, costOf: () => 100 });
  for (let i = 0; i < 5; i++) w.publish('k');
  w.run(1000);
  assert.equal(w.group.lag(), 0);
  w.consumers[0].pause();
  for (let i = 0; i < 25; i++) w.publish('k'); // offsets 5 to 29, of which 25 to 29 are left
  w.consumers[0].resume();
  w.clock.run(w.clock.now() + 50); // fetched, not committed
  w.make('m-2').start();
  w.run(5000);
  assert.equal(w.group.stats.lostRecords, 20);
  // A group that has never committed, and a rebalance after retention passed its first offset.
  const n = busWorld({ partitions: 1, retentionRecords: 3 });
  n.consumers[0].pause();
  for (let i = 0; i < 5; i++) n.publish('k');
  n.make('m-0').start(); // sorts first, so it takes the only partition
  n.run(1000);
  assert.deepEqual(n.seen.map((s) => s.offset), [2, 3, 4]);
  assert.equal(n.group.stats.lostRecords, 2);
});

test('bug_shared_correlation_id_hides_a_stuck_order: a flow is complete only when every order in it has ended', () => {
  const { sys, store, run } = simSystem({ logs: true, retry: { baseMs: 10, capMs: 100, maxAttempts: 3 } });
  sys.place(order(), { correlationId: 'shared' });
  sys.place(order(), { correlationId: 'shared', poison: true });
  run();
  const f = reconstructFlow(store.find('shared'), 'shared');
  assert.equal(f.complete, false);
  assert.equal(f.outcome, null);
  assert.deepEqual(f.stuck, { after: 'OrderPlaced', waitingFor: 'PaymentAuthorized', deadLettered: true });
  assert.equal(f.failures, 12, '3 attempts in each of 4 groups');
});

test('bug_replay_leaves_the_damaged_copy_in_place: after a replay the live analytics are the rebuilt ones', () => {
  const { clock, sys, run } = simSystem();
  placeMany(clock, sys, 20, 1);
  run();
  sys.place(order(), { poison: true });
  run();
  sys.analytics.state.orders = 999; // a bug in an earlier version of the projection
  const r = sys.rebuildAnalytics();
  assert.equal(r.matchesLive, false, 'the answer says that the old copy was wrong');
  assert.equal(r.skipped, 1, 'the dead-lettered poison event is skipped again, it does not stop the replay');
  assert.equal(sys.analytics.snapshot().orders, 20);
  assert.equal(sys.rebuildAnalytics().matchesLive, true);
  // Events that the live group had not read yet are in the rebuilt copy, and are counted once when they arrive.
  for (const c of sys.consumers.analytics) c.pause();
  placeMany(clock, sys, 10, 1);
  run();
  sys.rebuildAnalytics();
  for (const c of sys.consumers.analytics) c.resume();
  run();
  assert.equal(sys.analytics.snapshot().orders, 30);
  assert.equal(sys.lag('analytics'), 0);
});

test('bug_replay_after_retention_forgets_history: a log that lost its start does not replace the live analytics', () => {
  const { clock, sys, run } = simSystem({ partitions: 1, retentionRecords: 10 });
  placeMany(clock, sys, 30, 1);
  run();
  const r = sys.rebuildAnalytics();
  assert.equal(r.replaced, false);
  assert.equal(sys.analytics.snapshot().orders, 30);
});

test('bug_repeated_post_charges_the_customer_twice: with an Idempotency-Key a repeated order is placed, charged and announced once', () => {
  for (const [style, flow] of [['state', 'choreography'], ['notification', 'choreography'], ['state', 'orchestration']]) {
    const post = (opts) => {
      const { clock, sys, run } = simSystem({ style, flow });
      sys.place(order(), opts);
      clock.after(0, () => sys.place(order(), opts)); // the client's timeout was too short: the first order is still on its way
      run();
      sys.place(order(), opts); // and once more when it is delivered
      run();
      const { events, commands } = sys.published();
      const { authorized, declined } = sys.services.payment.stats;
      return { orders: sys.services.order.orders.size, charges: authorized + declined, events, commands, delivered: terminal(sys), pushes: sys.services.notification.stats.pushes };
    };
    const commands = flow === 'orchestration' ? 3 : 0;
    // Idempotent consumers do not help: they dedupe by order id, and each POST has made a new one.
    assert.deepEqual(post({}), { orders: 3, charges: 3, events: 18, commands: 3 * commands, delivered: 3, pushes: 6 }, `${style}, ${flow}: without a key`);
    assert.deepEqual(post({ idempotencyKey: 'dinner-1' }), { orders: 1, charges: 1, events: 6, commands, delivered: 1, pushes: 2 }, `${style}, ${flow}: with a key`);
  }
});
