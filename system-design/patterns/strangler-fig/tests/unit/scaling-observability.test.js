/**
 * Scaling the pipeline (partitioned CDC, repartitioning, traffic skew),
 * capacity planning, metrics and logs, and a short rollout simulation.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { ASSUMPTIONS, plan } from '../../src/capacity.js';
import { createLogger, requestIdFrom } from '../../src/log.js';
import { CONFIGS, WORKLOAD, makeRequests, runConfig } from '../../src/simulation.js';
import { changeStream, runPartitionedCdc, trafficShareOfUsers } from '../../src/scaling.js';
import { get, orderBody, orderId, send, stack } from '../helpers.js';

describe('partitioned CDC', () => {
  const stream = changeStream({ events: 4000, ratePerSec: 2000 });
  it('the change stream is deterministic', () => {
    assert.deepEqual(changeStream({ events: 50 }), changeStream({ events: 50 }));
  });
  it('more partitions cut the lag when the key spreads evenly', async () => {
    const one = await runPartitionedCdc({ stream, partitions: 1 });
    const four = await runPartitionedCdc({ stream, partitions: 4 });
    assert.ok(one.maxLagMs > 10 * four.maxLagMs, `${one.maxLagMs} vs ${four.maxLagMs}`);
  });
  it('a hot key puts a floor under the lag: partitioning by customer is skewed', async () => {
    const byOrder = await runPartitionedCdc({ stream, partitions: 16, keyBy: 'order' });
    const byCustomer = await runPartitionedCdc({ stream, partitions: 16, keyBy: 'customer' });
    assert.ok(byCustomer.busiestPartitionPct > 2 * byOrder.busiestPartitionPct);
    assert.ok(byCustomer.maxLagMs > byOrder.maxLagMs);
  });
  it('a repartition with a barrier never reorders a key', async () => {
    const r = await runPartitionedCdc({ stream, partitions: 4, applyMs: 2.5, repartition: { atMs: 1000, partitions: 8, barrier: true }, guarded: false });
    assert.deepEqual([r.reordered, r.wrongFinal], [0, 0]);
    assert.ok(r.barrierMs > 0);
  });
  it('1% of users is not 1% of requests when activity is skewed', () => {
    const [one] = trafficShareOfUsers(makeRequests({ ...WORKLOAD, durationSec: 120 }), WORKLOAD.users, [1]);
    assert.notEqual(one.requestsPct, one.usersPct);
  });
});

describe('capacity', () => {
  it('scales linearly in requests and sub-linearly nowhere it should not', () => {
    const a = plan(1);
    const b = plan(10);
    assert.equal(b.requestsPerSecPeak, 10 * a.requestsPerSecPeak);
    assert.ok(b.facadeInstances >= 6 * a.facadeInstances);
    assert.ok(b.cdcPartitions.forCatchUp > a.cdcPartitions.forCatchUp);
    assert.equal(a.requestsPerSecPeak, ASSUMPTIONS.avgRequestsPerSec * ASSUMPTIONS.peakFactor);
  });
  it('shadowing costs facade capacity', () => {
    const a = plan(100);
    assert.ok(a.facadeInstances >= a.facadeInstancesWithoutShadow);
    assert.ok(a.mirrorsPerSecPeak > 0);
  });
});

describe('metrics and logs', () => {
  it('requests are counted per route and backend, never per order id', async () => {
    const s = await stack({ orders_get: { mode: 'canary', percent: 50 } });
    for (let i = 1; i <= 40; i++) await s.timers.settle(() => s.facade.handle(get(`/orders/${orderId(i)}`, { 'x-user-id': `u${i}` })));
    await s.timers.settle(() => s.facade.handle(send('POST', '/orders', orderBody(1), { 'idempotency-key': 'm1' })));
    const text = s.registry.render();
    const line = (backend) => text.split('\n').find((l) => l.startsWith('facade_requests_total{') && l.includes('route="orders_get"') && l.includes(`backend="${backend}"`));
    const n = (l) => Number(l.slice(l.lastIndexOf(' ') + 1));
    assert.equal(n(line('legacy')) + n(line('new')), 40);
    assert.ok(n(line('new')) > 5 && n(line('legacy')) > 5);
    assert.match(text, /facade_requests_total\{backend="legacy",code="2xx",route="orders_create"\} 1/);
    assert.doesNotMatch(text, /o-\d{7}/);
    assert.match(text, /facade_route_percent\{route="orders_get"\} 50/);
    assert.match(text, /facade_added_latency_seconds_bucket/);
  });
  it('every log line of a request carries its request id', async () => {
    const lines = [];
    const logger = createLogger({ sink: (l) => lines.push(JSON.parse(l)), clock: { now: () => 0 } });
    const s = await stack({}, { facade: { logger } });
    await s.timers.settle(() => s.facade.handle(get(`/orders/${orderId(5)}`, { 'x-request-id': 'trace-5' })));
    assert.equal(lines.length, 1);
    assert.deepEqual([lines[0].msg, lines[0].requestId, lines[0].route, lines[0].backend], ['request', 'trace-5', 'orders_get', 'legacy']);
  });
  it('a request id from outside is kept only if it is safe', () => {
    assert.equal(requestIdFrom('abc-123'), 'abc-123');
    assert.equal(requestIdFrom('bad\nid', () => 'new'), 'new');
    assert.equal(requestIdFrom('x'.repeat(500), () => 'new'), 'new');
  });
});

describe('a short rollout simulation (4 minutes, 1-minute stages)', () => {
  const w = { ...WORKLOAD, durationSec: 240, stageSec: 60, bugAtSec: 90, cdcCrashAtSec: 150, cdcRestartAtSec: 160, manualRollbackAfterSec: 60, soakSec: 30, windowsSec: { long: 60, short: 10 } };
  it('burn-rate rollback limits the damage; the shadow gate avoids it; sync shadowing costs latency', async () => {
    const reqs = makeRequests(w);
    const r = {};
    for (const c of CONFIGS) r[c.name] = await runConfig(c, reqs, w);
    assert.ok(r['no-guard'].totals.bugErrors > 10 * Math.max(1, r['burn-rate'].totals.bugErrors));
    assert.ok(r['burn-rate'].totals.bugToRollbackSec <= 10);
    assert.equal(r['shadow-gate'].totals.bugErrors, 0);
    assert.equal(r['shadow-gate'].totals.candidate.verdict, 'rejected');
    assert.ok(r['shadow-sync'].facadeAddedMs.p95 > 5 * r['shadow-gate'].facadeAddedMs.p95);
    for (const c of CONFIGS) assert.equal(r[c.name].charges.doubleCharges, 0);
  });
});
