/**
 * The simulation, the capacity plan and the metrics: deterministic, fast
 * versions of what the load test and the README report.
 *
 * @author Animesh Kumar Dubey
 */

import assert from 'node:assert/strict';
import { test } from 'node:test';
import { capacityPlan, planAt } from '../../src/capacity.js';
import { mulberry32, SimClock } from '../../src/clock.js';
import { Registry } from '../../src/metrics.js';
import { attachSystem, createMetrics } from '../../src/observability.js';
import { CONFIGS, orderStream, runConfig, zipf } from '../../src/simulation.js';
import { OrderService } from '../../src/services.js';
import { placeMany, simSystem } from '../helpers.js';

const SHORT = { durationSec: 20, drainSec: 30 };
const config = (name) => CONFIGS.find((c) => c.name.startsWith(name));

test('the virtual clock runs callbacks in time order, ties in insertion order', () => {
  const c = new SimClock();
  const out = [];
  c.after(10, () => out.push('b'));
  c.after(5, () => out.push('a'));
  c.after(10, () => out.push('c'));
  const h = c.after(7, () => out.push('cancelled'));
  c.cancel(h);
  c.run(100);
  assert.deepEqual(out, ['a', 'b', 'c']);
  assert.equal(c.now(), 100);
});

test('the order stream is deterministic and every order is valid', () => {
  const a = orderStream(1);
  const b = orderStream(1);
  for (let i = 0; i < 500; i++) {
    const x = a();
    assert.deepEqual(x, b());
    assert.deepEqual(OrderService.validate(x), []);
  }
});

test('zipf picks rank 1 most often', () => {
  const pick = zipf(500, 1.1);
  const rand = mulberry32(1);
  let first = 0;
  for (let i = 0; i < 10_000; i++) if (pick(rand()) === 1) first++;
  assert.ok(first > 1200 && first < 2400, `${first}`);
});

test('a short baseline run finishes nearly every order with low latency', () => {
  const r = runConfig(config('baseline'), SHORT);
  assert.ok(r.orders > 1500);
  assert.ok(r.stuckOrders <= 1, `${r.stuckOrders} stuck`);
  assert.equal(r.lagAtEnd, 0);
  assert.ok(r.p99Ms < 1000, `p99 ${r.p99Ms}`);
  assert.ok(r.eventsPerOrder > 5.8 && r.eventsPerOrder < 6);
  assert.ok(r.duplicatesAbsorbed > 0, 'producer duplicates were absorbed');
});

test('the same run twice gives the same numbers', () => {
  assert.deepEqual(runConfig(config('baseline'), SHORT), runConfig(config('baseline'), SHORT));
});

test('too few partitions: payment falls behind and latency grows', () => {
  const base = runConfig(config('baseline'), SHORT);
  const two = runConfig(config('2 partitions'), SHORT);
  assert.equal(two.maxLagGroup, 'payment');
  assert.ok(two.p50Ms > 10 * base.p50Ms);
  assert.ok(base.completedPerSec > 0.97 * (base.completed / SHORT.durationSec));
  assert.ok(two.completedPerSec < 0.9 * (two.completed / SHORT.durationSec), 'orders finished in the drain time are not throughput');
});

test('capacity grows linearly with load and partitions bound consumers', () => {
  const p = capacityPlan();
  assert.deepEqual(p.at.map((x) => x.multiplier), [1, 10, 100]);
  assert.equal(p.at[0].peakOrdersPerSec, 250);
  assert.equal(p.at[1].peakEventsPerSec, 10 * p.at[0].peakEventsPerSec);
  for (const x of p.at) {
    assert.ok(x.partitionsPerTopic >= x.paymentConsumers);
    assert.equal(x.partitionsPerTopic % 8, 0);
    assert.ok(x.brokers >= 3);
  }
  assert.ok(planAt(100).brokers > planAt(1).brokers);
});

test('metrics are rendered in Prometheus text with the system counters', () => {
  const registry = new Registry();
  const m = createMetrics(registry);
  const { clock, sys, run } = simSystem({ onViewApplied: m.onViewApplied });
  attachSystem(registry, m, sys);
  placeMany(clock, sys, 10, 1);
  run();
  const text = registry.render();
  for (const name of ['events_published_total', 'consumer_lag_events', 'consumer_group_members', 'duplicates_absorbed_total', 'read_model_lag_seconds_bucket', 'order_flow_duration_seconds_count', 'dlq_depth']) {
    assert.match(text, new RegExp(`^${name}`, 'm'), name);
  }
  assert.match(text, /^consumer_lag_events\{group="payment"\} 0$/m);
  assert.match(text, /^order_flow_duration_seconds_count 10$/m);
});
