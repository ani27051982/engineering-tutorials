/**
 * The whole flow on a virtual clock: choreography and orchestration, thin
 * and fat events, idempotent services, replay, and tracing from logs.
 *
 * @author Animesh Kumar Dubey
 */

import assert from 'node:assert/strict';
import { test } from 'node:test';
import { SimClock } from '../../src/clock.js';
import { FLOW, makeEvent } from '../../src/events.js';
import { idFrom, LogStore } from '../../src/log.js';
import { ValidationError } from '../../src/services.js';
import { createSystem, SIM_COSTS } from '../../src/system.js';
import { reconstructFlow } from '../../src/tracing.js';
import { order, placeMany, simSystem } from '../helpers.js';

const statuses = (sys) => {
  const out = {};
  for (const o of sys.view.orders.values()) out[o.status] = (out[o.status] ?? 0) + 1;
  return out;
};

for (const [style, flow] of [['state', 'choreography'], ['notification', 'choreography'], ['state', 'orchestration']]) {
  test(`${style} events with ${flow}: every order ends delivered or cancelled`, () => {
    const { clock, sys, run } = simSystem({ style, flow, costs: SIM_COSTS });
    const ids = placeMany(clock, sys, 300, 2);
    run(60_000);
    assert.equal(ids.length, 300);
    const s = statuses(sys);
    assert.equal((s.DELIVERED ?? 0) + (s.CANCELLED ?? 0), 300, JSON.stringify(s));
    assert.ok(s.CANCELLED > 0 && s.CANCELLED < 20, `${s.CANCELLED} declined of 300 (2%)`);
    assert.equal(Object.values(sys.lags()).reduce((a, b) => a + b, 0), 0);
    assert.equal(sys.dlqCount(), 0);
    assert.equal(sys.rebuildAnalytics().matchesLive, true);
  });
}

test('thin events cost call-backs to the order service; fat events cost none', () => {
  const thin = simSystem({ style: 'notification' });
  placeMany(thin.clock, thin.sys, 50, 1);
  thin.run();
  const fat = simSystem({ style: 'state' });
  placeMany(fat.clock, fat.sys, 50, 1);
  fat.run();
  assert.ok(thin.sys.callbacksMade() / 50 > 5);
  assert.equal(fat.sys.callbacksMade(), 0);
  assert.ok(fat.sys.published().bytes / fat.sys.published().events > thin.sys.published().bytes / thin.sys.published().events);
});

test('with thin events, an order read API outage stops the flow; with fat events it does not', () => {
  for (const style of ['notification', 'state']) {
    const { clock, sys, run } = simSystem({ style, retry: { baseMs: 50, capMs: 500, maxAttempts: 3 } });
    sys.services.order.readApiDown = true;
    placeMany(clock, sys, 20, 1);
    run(5000);
    const done = (statuses(sys).DELIVERED ?? 0) + (statuses(sys).CANCELLED ?? 0);
    if (style === 'notification') assert.equal(done, 0);
    else assert.equal(done, 20);
    sys.services.order.readApiDown = false;
    run(10_000);
    assert.equal((statuses(sys).DELIVERED ?? 0) + (statuses(sys).CANCELLED ?? 0), 20, style);
    assert.equal(sys.dlqCount(), 0, 'a transient outage is retried, never dead-lettered');
  }
});

test('producer duplicates are absorbed: one payment per order', () => {
  const { clock, sys, run } = simSystem({ producerDuplicateRate: 0.3, seed: 5 });
  placeMany(clock, sys, 100, 1);
  run();
  const pay = sys.services.payment;
  assert.equal(pay.payments.size, 100);
  assert.equal(pay.stats.authorized + pay.stats.declined, 100);
  assert.ok(sys.duplicatesAbsorbed() > 50);
  assert.equal(sys.analytics.snapshot().orders, 100);
});

test('invalid orders are refused before anything is published', () => {
  const { sys } = simSystem();
  assert.throws(() => sys.place(order({ city: 'Atlantis' })), ValidationError);
  assert.throws(() => sys.place(order({ items: [] })), ValidationError);
  assert.throws(() => sys.place(order({ customerId: 'bad id with spaces' })), ValidationError);
  for (const city of ['constructor', 'toString', '__proto__']) assert.throws(() => sys.place(order({ city })), ValidationError, city);
  for (const price of [0, 0.001, 0.015, 1000.01]) assert.throws(() => sys.place(order({ items: [{ sku: 'a', qty: 1, price }] })), ValidationError, String(price));
  assert.equal(sys.published().events, 0);
});

test('orchestration needs the state style', () => {
  assert.throws(() => createSystem({ clock: new SimClock(), style: 'notification', flow: 'orchestration' }), RangeError);
});

test('an unknown style or flow, or a bad partition count, is refused at start', () => {
  const make = (o) => () => createSystem({ clock: new SimClock(), ...o });
  assert.throws(make({ style: 'thin' }), RangeError);
  assert.throws(make({ flow: 'orchestrated' }), RangeError);
  for (const partitions of [0, -1, 1.5, NaN]) assert.throws(make({ partitions }), RangeError, String(partitions));
});

test('a cancel command carries its reason into OrderCancelled', () => {
  const { sys } = simSystem({ flow: 'orchestration' });
  const { order: o } = sys.place(order());
  sys.services.order.handle(makeEvent({ id: 'cmd-1', type: 'CancelOrder', key: o.orderId, correlationId: 'c', producer: 'orchestrator', orderVersion: 1, data: { orderId: o.orderId, reason: 'fraud', customerId: 'c-1' } }));
  const cancelled = [0, 1, 2, 3, 4, 5, 6, 7].flatMap((p) => sys.bus.read('orders', p, 0, Infinity)).map((r) => r.event).find((e) => e.type === 'OrderCancelled');
  assert.equal(cancelled.data.reason, 'fraud');
});

test('a flow is rebuilt from log lines as a causation tree', () => {
  const { sys, store, run } = simSystem({ logs: true, costs: SIM_COSTS });
  sys.place(order(), { correlationId: 'trace-me' });
  run();
  const f = reconstructFlow(store.find('trace-me'), 'trace-me');
  assert.equal(f.complete, true);
  assert.equal(f.outcome, 'DELIVERED');
  assert.deepEqual(f.steps.map((s) => s.type), FLOW);
  assert.deepEqual(f.steps.map((s) => s.depth), [0, 1, 2, 3, 4, 5]);
  for (let i = 1; i < f.steps.length; i++) assert.equal(f.steps[i].causationId, f.steps[i - 1].eventId);
  assert.ok(f.steps[0].handledBy.includes('payment'));
  assert.ok(f.services.includes('notification'));
  assert.equal(f.tree.length, 6);
});

test('a poison order shows up as a stuck flow with its dead letters', () => {
  const { sys, store, run } = simSystem({ logs: true, retry: { baseMs: 10, capMs: 100, maxAttempts: 2 } });
  sys.place(order(), { correlationId: 'bad-one', poison: true });
  sys.place(order(), { correlationId: 'good-one' });
  run();
  const bad = reconstructFlow(store.find('bad-one'), 'bad-one');
  assert.equal(bad.complete, false);
  assert.deepEqual({ after: bad.stuck.after, waitingFor: bad.stuck.waitingFor }, { after: 'OrderPlaced', waitingFor: 'PaymentAuthorized' });
  assert.ok(bad.deadLettered.some((d) => d.service === 'payment'));
  assert.ok(bad.failures > 0);
  assert.equal(reconstructFlow(store.find('good-one'), 'good-one').complete, true);
  assert.ok(sys.dlqCount() >= 1);
});

test('tracing skips torn lines and returns null for an unknown id', () => {
  assert.equal(reconstructFlow(['{"bad json'], 'x'), null);
  assert.equal(reconstructFlow([], 'x'), null);
});

test('the log store keeps the newest lines and indexes them by correlation id', () => {
  const s = new LogStore({ max: 3 });
  for (let i = 0; i < 5; i++) s.add(JSON.stringify({ msg: 'x', correlationId: i % 2 ? 'odd' : 'even', i }));
  assert.equal(s.size, 3);
  assert.deepEqual(s.find('even').map((l) => JSON.parse(l).i), [2, 4]);
  assert.deepEqual(s.find('odd').map((l) => JSON.parse(l).i), [3]);
});

test('correlation ids from clients are kept only when safe', () => {
  assert.equal(idFrom('abc-123'), 'abc-123');
  assert.equal(idFrom('bad\nid', () => 'fresh'), 'fresh');
  assert.equal(idFrom('x'.repeat(500), () => 'fresh'), 'fresh');
  assert.equal(idFrom(undefined, () => 'fresh'), 'fresh');
});
