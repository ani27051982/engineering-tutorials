/**
 * Named regressions: each test reproduces a bug that serverless systems
 * really ship (the name says which), shows the naive version going wrong,
 * and proves the lesson's fix does not.
 *
 * @author Animesh Kumar Dubey
 */

import assert from 'node:assert/strict';
import { test } from 'node:test';
import { createApp } from '../../src/app.js';
import { AsyncInvoker } from '../../src/async.js';
import { mulberry32, SimClock } from '../../src/clock.js';
import { ConnectionProxy, Database } from '../../src/db.js';
import { createServices, functionDefs, productId } from '../../src/functions.js';
import { chargeBatchHandler, chargeHandler } from '../../src/idempotency.js';
import { Registry } from '../../src/metrics.js';
import { attachApp, createMetrics } from '../../src/observability.js';
import { Orchestrator } from '../../src/orchestrator.js';
import { Platform } from '../../src/platform.js';
import { EventSourceMapping, MessageQueue } from '../../src/queue.js';
import { connectionsScenario, DUPLICATE_CAUSES } from '../../scripts/scenarios.js';
import { fixedFn, simPlatform } from '../helpers.js';

/** A charge function on a virtual clock with the given mode; returns the payment provider. */
function chargeWorld(mode, { timeoutMs = 6000, cardMs = 800 } = {}) {
  const clock = new SimClock();
  const services = createServices({ clock, chargeMode: mode, replicaLagMs: 100 });
  const platform = new Platform({ clock, rand: mulberry32(3), services });
  const deps = { store: services.store, provider: services.provider, mode };
  const done = (id) => services.store.records.get(id)?.status === 'COMPLETED';
  const model = (e) => ({ cpuMs: 1, ioMs: done(e.Records ? e.Records[0].body.orderId : e.orderId) ? 5 : typeof cardMs === 'function' ? cardMs() : cardMs, memMb: 10 });
  return { clock, services, platform, deps, model, timeoutMs };
}

test('bug_timeout_after_charge_charges_twice: the function dies after the card was charged; the async retry charges again unless the provider gets an idempotency key', () => {
  const run = (mode) => {
    const w = chargeWorld(mode);
    // The card network answers in 1,200 ms for the first minute; the timeout is 1 s.
    w.platform.register({ name: 'charge', memoryMb: 256, timeoutMs: 1000, model: (e) => ({ cpuMs: 1, ioMs: w.services.store.records.get(e.orderId)?.status === 'COMPLETED' ? 5 : w.clock.now() < 60_000 ? 1200 : 800, memMb: 10 }), handler: chargeHandler(w.deps) });
    const inv = new AsyncInvoker({ platform: w.platform, clock: w.clock });
    inv.invoke('charge', { orderId: 'ord-1', amountCents: 999 });
    w.clock.run(600_000);
    return w.services.provider.stats.charges;
  };
  assert.equal(run('store'), 2, 'an idempotency table alone: the claim expired, nothing recorded, charged again');
  assert.equal(run('store+key'), 1, 'the provider replays the first charge for the same key');
});

test('bug_visibility_timeout_shorter_than_function_redelivers: a 500 ms visibility timeout and an 800 ms function deliver every message twice', () => {
  const run = (visibilityTimeoutMs, mode) => {
    const w = chargeWorld(mode);
    w.platform.register({ name: 'charge', memoryMb: 256, timeoutMs: 6000, model: w.model, handler: chargeBatchHandler(w.deps) });
    const q = new MessageQueue({ name: 'payments', clock: w.clock, visibilityTimeoutMs, maxReceives: 5 });
    new EventSourceMapping({ queue: q, platform: w.platform, functionName: 'charge', clock: w.clock, batchSize: 1, maxConcurrency: 10 }).start();
    for (let i = 0; i < 10; i++) w.clock.after(i * 2000, () => q.send(`ord-${i}`, { orderId: `ord-${i}`, amountCents: 100 }));
    w.clock.run(120_000);
    return { redeliveries: q.stats.redeliveries, extra: w.services.provider.summary().extraCharges };
  };
  const bug = run(500, 'naive');
  assert.ok(bug.redeliveries >= 10 && bug.extra === bug.redeliveries, `every redelivery charged again: ${JSON.stringify(bug)}`);
  assert.equal(run(500, 'store').extra, 0, 'the store sees the delivery in progress');
  assert.deepEqual(run(6 * 6000, 'naive'), { redeliveries: 0, extra: 0 }, 'the fix: visibility timeout of six times the function timeout');
});

test('bug_check_then_act_idempotency_charges_twice_under_concurrency: reading "already charged?" from a replica and then charging lets two deliveries at once both charge', () => {
  const run = (mode) => {
    const w = chargeWorld(mode);
    w.platform.register({ name: 'charge', memoryMb: 256, timeoutMs: 6000, model: w.model, handler: chargeHandler(w.deps) });
    const inv = new AsyncInvoker({ platform: w.platform, clock: w.clock, retryDelaysMs: [1000, 2000] });
    for (let i = 0; i < 10; i++) {
      inv.invoke('charge', { orderId: `ord-${i}`, amountCents: 100 });
      inv.invoke('charge', { orderId: `ord-${i}`, amountCents: 100 });
    }
    w.clock.run(60_000);
    return w.services.provider.summary().extraCharges;
  };
  assert.equal(run('eventual'), 10);
  assert.equal(run('store'), 0, 'a conditional write lets exactly one delivery claim the order');
});

test('bug_only_store_plus_key_survives_every_duplicate: across all four causes of duplicates, only the conditional claim plus the provider key never double-charges', async () => {
  const { asyncScenario } = await import('../../scripts/scenarios.js');
  const m = asyncScenario().doubleCharge;
  for (const cause of DUPLICATE_CAUSES) {
    assert.equal(m.find((c) => c.cause === cause && c.mode === 'store+key').extraCharges, 0, cause);
    assert.ok(m.find((c) => c.cause === cause && c.mode === 'naive').extraCharges > 0, cause);
  }
});

test('bug_direct_pool_per_instance_exhausts_database: a pool of 10 per instance and 1,500 req/s break a 100-connection database; a proxy does not', () => {
  const rows = Object.fromEntries(connectionsScenario().rows.map((r) => [r.case.split(',')[0] + r.case.split(',')[1], r]));
  const direct = rows['direct pool of 10 per instance'];
  const proxy = rows['proxy 80 connections'];
  assert.ok(direct.errorPct > 50 && direct.errors.TooManyConnections > 1000);
  assert.equal(direct.heldByIdleInstances, 100, 'idle instances keep their connections');
  assert.equal(proxy.errorPct, 0);
  assert.ok(proxy.dbPeak <= 80);
});

test('bug_noisy_neighbour_throttles_api_without_reservation: a batch job takes the whole account limit; a reservation keeps the API answering', () => {
  const run = (reserved) => {
    const w = simPlatform({ accountLimit: 100, minUnreserved: 20 });
    w.platform.register(fixedFn('api'));
    w.platform.register(fixedFn('batch', { ioMs: 10_000, def: { timeoutMs: 30_000 } }));
    if (reserved) w.platform.setConcurrency('api', { reserved });
    for (let i = 0; i < 200; i++) w.invoke('batch');
    for (let i = 0; i < 20; i++) w.invoke('api', {}, {}, 1000);
    w.run();
    return w.platform.stats('api').throttled;
  };
  assert.equal(run(null), 20);
  assert.equal(run(30), 0);
});

test('bug_unordered_consumers_apply_stale_update: concurrent batches with retries apply an older update after a newer one; ordered lanes do not', () => {
  const run = (ordered) => {
    const w = simPlatform();
    const fail = mulberry32(8);
    const last = new Map();
    let stale = 0;
    w.platform.register(fixedFn('apply', { handler: (e) => {
      if (fail() < 0.1) throw new Error('blip');
      for (const r of e.Records) {
        if ((last.get(r.key) ?? 0) > r.seq) stale++;
        last.set(r.key, Math.max(last.get(r.key) ?? 0, r.seq));
      }
    } }));
    const q = new MessageQueue({ name: 'q', clock: w.clock, partitions: 2, ordered, lanesPerPartition: 2, maxReceives: 10 });
    new EventSourceMapping({ queue: q, platform: w.platform, functionName: 'apply', clock: w.clock, batchSize: 3, maxConcurrency: 4, retryDelayMs: 100 }).start();
    for (let i = 0; i < 500; i++) w.clock.after(i * 2, () => q.send(`acct-${i % 5}`, {}));
    w.run(120_000);
    return stale;
  };
  assert.ok(run(false) > 0);
  assert.equal(run(true), 0);
});

test('bug_memory_leak_across_warm_invocations_ooms: a module-level cache grows on every warm call until the instance runs out of memory', () => {
  const w = simPlatform();
  w.platform.register(fixedFn('f', { memMb: 40, def: { memoryMb: 256, baseMemMb: 70, leakMbPerInvocation: 6 } }));
  for (let i = 0; i < 40; i++) w.invoke('f', {}, {}, i * 1000);
  w.run(120_000);
  const ooms = w.reports.filter((r) => r.outcome === 'oom').length;
  assert.equal(ooms, 1, 'one instance, one OOM after 25 warm calls');
  const fixed = simPlatform();
  fixed.platform.register(fixedFn('f', { memMb: 40, def: { memoryMb: 256, baseMemMb: 70 } }));
  for (let i = 0; i < 40; i++) fixed.invoke('f', {}, {}, i * 1000);
  fixed.run(120_000);
  assert.equal(fixed.reports.filter((r) => r.outcome === 'oom').length, 0, 'a bounded cache never does');
});

test('bug_compensation_races_running_reservation: the release step must not start before reservations still in flight finish', () => {
  const clock = new SimClock();
  const services = createServices({ clock });
  const platform = new Platform({ clock, rand: mulberry32(4), services });
  for (const d of functionDefs({ profile: 'sim', services })) platform.register(d);
  // reserve-stock: the sold-out item fails fast; the others are slow.
  platform.fn('reserve-stock').def.model = (e) => ({ cpuMs: 1, ioMs: e.item.sku === 'sold-out' ? 1 : 500, memMb: 10 });
  const orch = new Orchestrator({ platform, clock });
  const items = [{ sku: 'sold-out', qty: 1 }, ...Array.from({ length: 5 }, (_, i) => ({ sku: productId(i + 1), qty: 1 }))];
  const ex = orch.start({ name: 'checkout', startAt: 'Reserve', states: {
    Reserve: { type: 'map', itemsKey: 'items', fn: 'reserve-stock', maxConcurrency: 10, next: 'Done', catch: { next: 'Release' } },
    Release: { type: 'map', itemsKey: 'items', fn: 'release-stock', maxConcurrency: 10, next: 'Failed' },
    Failed: { type: 'fail', error: 'released' },
    Done: { type: 'succeed' },
  } }, { orderId: 'ord-race', customerId: 'c', items });
  clock.run(60_000);
  assert.equal(orch.view(ex).status, 'FAILED');
  for (let i = 1; i <= 5; i++) assert.equal(services.stock.get(productId(i)), 1000, `${productId(i)} released after its reservation landed`);
});

test('bug_low_max_receives_dead_letters_throttled_messages: a throttled poll still counts as a receive, so a busy account dead-letters good messages; reserving the consumer\'s concurrency fixes it', () => {
  const run = (reserved) => {
    const w = simPlatform({ accountLimit: 3, minUnreserved: 1 });
    w.platform.register(fixedFn('consumer', { ioMs: 500 }));
    w.platform.register(fixedFn('hog', { ioMs: 20_000, def: { timeoutMs: 30_000 } }));
    if (reserved) w.platform.setConcurrency('consumer', { reserved });
    for (let i = 0; i < 3; i++) w.invoke('hog');
    const q = new MessageQueue({ name: 'q', clock: w.clock, visibilityTimeoutMs: 30_000, maxReceives: 2 });
    new EventSourceMapping({ queue: q, platform: w.platform, functionName: 'consumer', clock: w.clock, batchSize: 5, maxConcurrency: 2 }).start();
    for (let i = 0; i < 20; i++) q.send(`k-${i}`, {});
    w.run(120_000);
    return { dlq: q.dlq.size, deleted: q.stats.deleted };
  };
  assert.deepEqual(run(null), { dlq: 20, deleted: 0 }, 'every message throttled twice and dead-lettered, none processed');
  assert.deepEqual(run(2), { dlq: 0, deleted: 20 });
});

test('bug_scale_to_zero_drops_provisioned_capacity: provisioned instances stay through a long quiet period, on-demand ones do not', () => {
  const w = simPlatform();
  w.platform.register(fixedFn('f', { def: { idleTimeoutMs: 60_000 } }));
  w.platform.setConcurrency('f', { provisioned: 3 });
  for (let i = 0; i < 6; i++) w.invoke('f', {}, {}, 1000);
  w.run(3_600_000);
  const f = w.platform.fn('f');
  assert.equal(f.instances.size, 3);
  assert.equal([...f.instances.values()].every((i) => i.provisioned), true);
});

test('bug_db_proxy_hides_connection_errors_behind_queueing: past its connections the proxy queues and then times out, it never opens more', () => {
  const clock = new SimClock();
  const db = new Database({ maxConnections: 100 });
  const proxy = new ConnectionProxy({ db, clock, maxConnections: 5, borrowTimeoutMs: 300 });
  const platform = new Platform({ clock, rand: mulberry32(2), db: proxy });
  platform.register(fixedFn('f', { ioMs: 200, def: { usesDb: true } }));
  const out = [];
  for (let i = 0; i < 30; i++) platform.invoke('f', {}, {}, (r) => out.push(r));
  clock.run(60_000);
  assert.equal(db.stats.peak, 5);
  assert.ok(out.some((r) => r.errorType === 'BorrowTimeout'), 'waiters past the borrow timeout fail visibly');
});

/** The shop on a virtual clock, with a way to run one checkout to its end. */
function checkoutWorld({ seed = 4, chargeMode = 'store+key' } = {}) {
  const clock = new SimClock();
  const app = createApp({ clock, profile: 'sim', seed, chargeMode });
  const { services } = app;
  const net = (id) => services.provider.charges.filter((c) => c.orderId === id && !c.refunded).length;
  const checkout = (orderId, opts = {}) => app.orchestrator.start(app.workflows.checkout, { orderId, customerId: 'c', items: [{ sku: productId(1), qty: 2 }, { sku: productId(2), qty: 1 }] }, opts);
  return { clock, app, services, provider: services.provider, net, checkout, run: (ms = 120_000) => clock.run(clock.now() + ms) };
}

test('bug_failed_checkout_keeps_the_charge: a step after the charge fails for good; the card is refunded, once, and the stock comes back', () => {
  const w = checkoutWorld();
  w.app.platform.setFault('notify', { errorRate: 1 });
  const ex = w.checkout('ord-paid');
  w.run();
  assert.equal(ex.status, 'FAILED');
  assert.equal(w.provider.stats.charges, 1, 'the card was charged before notify failed');
  assert.equal(w.provider.stats.refunds, 1, 'and refunded once');
  assert.equal(w.provider.stats.refundedCents, w.provider.stats.amountCents, 'in full');
  assert.equal(w.net('ord-paid'), 0);
  assert.equal(w.services.stock.get(productId(1)), 1000);
  assert.equal(w.services.stock.get(productId(2)), 1000);
});

test('bug_charge_that_timed_out_is_never_refunded: the card is charged, then every try of the charge step times out; the checkout fails, so the charge must go back', () => {
  const w = checkoutWorld();
  w.app.platform.setFault('charge', { extraMs: 8000 }); // past the 6 s timeout, after the card network has charged
  const ex = w.checkout('ord-slow');
  w.run();
  assert.equal(ex.status, 'FAILED');
  assert.equal(w.provider.stats.charges, 1);
  assert.equal(w.provider.stats.refunds, 1);
  assert.equal(w.net('ord-slow'), 0);
});

test('bug_refund_retried_pays_back_twice: the refund step times out after the card network has paid the money back; its retries pay nothing more', () => {
  const w = checkoutWorld();
  w.app.platform.setFault('notify', { errorRate: 1 });
  w.app.platform.setFault('refund', { extraMs: 8000 });
  w.clock.after(20_000, () => w.app.platform.setFault('refund', {}));
  const ex = w.checkout('ord-retry');
  w.run();
  assert.equal(ex.status, 'FAILED');
  assert.ok(ex.history.filter((h) => h.type === 'TaskRetry' && h.state === 'Refund').length >= 2, 'the refund step was retried');
  assert.equal(w.provider.stats.refunds, 1);
  assert.equal(w.provider.stats.refundedCents, w.provider.stats.amountCents);
});

test('bug_refunded_order_counts_as_paid: buying again with the id of a refunded order must not get the goods on the old, refunded charge', () => {
  const w = checkoutWorld();
  w.app.platform.setFault('notify', { errorRate: 1 });
  w.checkout('ord-again');
  w.run();
  w.app.platform.setFault('notify', { errorRate: 0 });
  const again = w.checkout('ord-again');
  w.run();
  assert.equal(again.status, 'FAILED', 'the order id is closed; a new order needs a new id');
  assert.equal(w.provider.stats.charges, 1);
  assert.equal(w.provider.stats.refunds, 1);
  assert.equal(w.services.stock.get(productId(1)), 1000);
});

test('bug_refund_takes_back_someone_elses_payment: an order paid through the queue stays paid when a checkout with the same order id fails', () => {
  const w = checkoutWorld();
  w.app.platform.invoke('create-order', { orderId: 'ord-queue', customerId: 'c', items: [{ sku: productId(1), qty: 2 }] });
  w.run(10_000);
  assert.equal(w.provider.chargesFor('ord-queue'), 1);
  w.app.platform.setFault('notify', { errorRate: 1 });
  w.checkout('ord-queue');
  w.run();
  assert.equal(w.provider.stats.refunds, 0);
  assert.equal(w.net('ord-queue'), 1);
});

test('bug_oldest_message_age_hides_messages_waiting_for_a_retry: a message that fails again and again is the oldest one; its age must keep growing while it waits', () => {
  const clock = new SimClock();
  const q = new MessageQueue({ name: 'payments', clock, visibilityTimeoutMs: 30_000, maxReceives: 10 });
  q.send('k', {});
  clock.run(1000);
  const b = q.receive(1);
  assert.equal(q.oldestAgeMs(), 1000, 'in flight');
  clock.run(5000);
  q.complete(b, { failed: 'all', retryDelayMs: 60_000 });
  clock.run(50_000);
  q.send('k2', {});
  assert.equal(q.oldestAgeMs(), 50_000, 'waiting for its retry, behind a newer message that is ready');
  q.complete(q.receive(1));
  assert.equal(q.oldestAgeMs(), 50_000);
  clock.run(65_000);
  q.complete(q.receive(1));
  assert.equal(q.oldestAgeMs(), 0, 'all deleted');
});

test('bug_payments_visibility_timeout_below_six_function_timeouts: the running app follows the rule its guide gives', () => {
  const { app } = checkoutWorld();
  assert.ok(app.queues.payments.visibilityTimeoutMs >= 6 * app.platform.fn('charge').timeoutMs, `${app.queues.payments.visibilityTimeoutMs} ms for a ${app.platform.fn('charge').timeoutMs} ms function`);
});

test('bug_removed_reservation_stays_in_metrics: after the reservation is removed, /metrics must not show it any more', () => {
  const registry = new Registry();
  const m = createMetrics(registry);
  const { app } = checkoutWorld();
  attachApp(registry, m, app);
  app.platform.setConcurrency('charge', { reserved: 7 });
  app.platform.setConcurrency('notify', { reserved: 3 });
  assert.match(registry.render(), /function_reserved_concurrency\{function="charge"\} 7/);
  app.platform.setConcurrency('charge', { reserved: null });
  const text = registry.render();
  assert.doesNotMatch(text, /function_reserved_concurrency\{function="charge"\}/);
  assert.match(text, /function_reserved_concurrency\{function="notify"\} 3/, 'the other reservation is still there');
});
