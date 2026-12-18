/**
 * Read models: the version-checked order view, the naive view it
 * replaces, and the analytics projection that is rebuilt by replay.
 *
 * @author Animesh Kumar Dubey
 */

import assert from 'node:assert/strict';
import { test } from 'node:test';
import { mulberry32, SimClock } from '../../src/clock.js';
import { FLOW, makeEvent } from '../../src/events.js';
import { AnalyticsProjection, NaiveView, OrderView } from '../../src/projections.js';

const details = (e) => e.data;
const flowEvents = (key = 'ord-1', city = 'Berlin', currency = 'EUR', total = 20) => FLOW.map((type, i) => makeEvent({
  id: `${key}-e${i + 1}`, type, key, correlationId: `flow-${key}`, producer: 'test', orderVersion: i + 1,
  data: type === 'OrderPlaced' ? { orderId: key, customerId: 'c', restaurantId: 'r', city, items: [], total, currency } : { orderId: key, courierId: 'courier-1' },
}));

test('the order view applies events in version order and ignores duplicates', () => {
  const v = new OrderView({ clock: new SimClock(), details });
  const ev = flowEvents();
  assert.equal(v.apply(ev[0]), 'applied');
  assert.equal(v.apply(ev[0]), 'duplicate');
  assert.equal(v.apply(ev[1]), 'applied');
  assert.equal(v.get('ord-1').status, 'PAID');
  assert.equal(v.get('ord-1').version, 2);
});

test('the order view parks an early event and applies it once the gap fills', () => {
  const v = new OrderView({ clock: new SimClock(), details });
  const ev = flowEvents();
  v.apply(ev[0]);
  assert.equal(v.apply(ev[3]), 'parked');
  assert.equal(v.apply(ev[2]), 'parked');
  assert.deepEqual(v.gaps(), [{ orderId: 'ord-1', have: 1, waiting: [3, 4] }]);
  assert.equal(v.get('ord-1').status, 'PLACED');
  assert.equal(v.apply(ev[1]), 'applied');
  assert.equal(v.get('ord-1').status, 'READY');
  assert.equal(v.get('ord-1').version, 4);
  assert.deepEqual(v.gaps(), []);
  assert.equal(v.stats.unparked, 2);
});

test('any arrival order gives the same final view', () => {
  const rand = mulberry32(9);
  for (let trial = 0; trial < 50; trial++) {
    const ev = flowEvents();
    const shuffled = [...ev, ev[2], ev[4]].sort(() => rand() - 0.5);
    const v = new OrderView({ clock: new SimClock(), details });
    for (const e of shuffled) v.apply(e);
    const o = v.get('ord-1');
    assert.equal(o.status, 'DELIVERED');
    assert.equal(o.version, 6);
    assert.equal(o.courierId, 'courier-1');
  }
});

test('the naive view (last write wins) moves the status backwards on a late event', () => {
  const ev = flowEvents();
  const naive = new NaiveView();
  for (const e of [ev[0], ev[1], ev[3], ev[2]]) naive.apply(e);
  assert.equal(naive.get('ord-1').status, 'ACCEPTED');
  assert.equal(naive.stats.regressions, 1);
});

test('a failing details read leaves the view unchanged (the record will be retried)', () => {
  let fail = true;
  const v = new OrderView({ clock: new SimClock(), details: (e) => {
    if (fail) throw new Error('down');
    return e.data;
  } });
  const ev = flowEvents();
  assert.throws(() => v.apply(ev[0]));
  assert.equal(v.get('ord-1'), null);
  fail = false;
  assert.equal(v.apply(ev[0]), 'applied');
});

test('analytics deduplicates by order and event type; the naive counter double counts', () => {
  const a = new AnalyticsProjection({ details });
  const n = new AnalyticsProjection({ details, dedupe: false });
  const ev = flowEvents('ord-1', 'London', 'GBP', 12.5);
  for (const e of [...ev, ev[0], ev[5]]) {
    a.apply(e);
    n.apply(e);
  }
  assert.equal(a.snapshot().orders, 1);
  assert.equal(a.snapshot().valueCents.GBP, 1250);
  assert.equal(a.snapshot().delivered, 1);
  assert.equal(a.stats.duplicates, 2);
  assert.equal(n.snapshot().orders, 2);
  assert.equal(n.snapshot().valueCents.GBP, 2500);
  assert.equal(n.snapshot().delivered, 2);
});

test('analytics updates commute: shuffled input gives the same snapshot', () => {
  const rand = mulberry32(4);
  const events = [];
  for (let i = 0; i < 40; i++) events.push(...flowEvents(`ord-${i}`, i % 2 ? 'Paris' : 'London', i % 2 ? 'EUR' : 'GBP', 10 + i));
  const a = new AnalyticsProjection({ details });
  for (const e of events) a.apply(e);
  const b = new AnalyticsProjection({ details });
  for (const e of [...events].sort(() => rand() - 0.5)) b.apply(e);
  assert.deepEqual(b.snapshot(), a.snapshot());
  assert.equal(a.snapshot().byCity.London.orders, 20);
});
