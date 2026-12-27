/**
 * Staged rollout with burn-rate rollback, and the two cutover strategies
 * with reverse sync.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { VirtualScheduler } from '../../src/clock.js';
import { cutover, reverseSync, waitFor } from '../../src/cutover.js';
import { verifyChecksums } from '../../src/migration.js';
import { BurnRateMonitor, RolloutController } from '../../src/rollout.js';
import { RuleStore, makeRules } from '../../src/rules.js';
import { get, migrated, localStack, orderBody, send } from '../helpers.js';

const feed = (timers, monitor, { perSec, seconds, failEvery = 0, route = 'orders_get' }) => {
  let n = 0;
  for (let s = 0; s < seconds; s++) {
    for (let i = 0; i < perSec; i++) {
      const k = ++n;
      timers.setTimeout(() => monitor.record({ route, backend: 'new', status: 200, failure: failEvery && k % failEvery === 0 ? '5xx' : null, at: timers.now() }), s * 1000 + i);
    }
  }
};

describe('BurnRateMonitor', () => {
  it('burn rate = error rate / error budget, per window', async () => {
    const timers = new VirtualScheduler(0);
    const m = new BurnRateMonitor({ timers, routes: ['orders_get'], slo: 0.999, longMs: 60_000, shortMs: 5000 });
    feed(timers, m, { perSec: 100, seconds: 10, failEvery: 100 });
    await timers.run(10_000);
    const w = m.window(60_000);
    assert.deepEqual([w.total, w.errors], [1000, 10]);
    assert.ok(Math.abs(w.burnRate - 10) < 1e-9, `${w.burnRate}`);
  });
  it('counts only the new backend and the watched routes', () => {
    const timers = new VirtualScheduler(0);
    const m = new BurnRateMonitor({ timers, routes: ['orders_get'] });
    m.record({ route: 'orders_get', backend: 'legacy', failure: '5xx', at: 0 });
    m.record({ route: 'customers_get', backend: 'new', failure: '5xx', at: 0 });
    assert.equal(m.window(300_000).total, 0);
  });
});

describe('RolloutController', () => {
  it('promotes 1 -> 10 -> 50 -> 100 while healthy', async () => {
    const timers = new VirtualScheduler(0);
    const rules = new RuleStore(makeRules(), timers);
    const monitor = new BurnRateMonitor({ timers, routes: ['orders_get'] });
    const c = new RolloutController({ rules, scope: 'orders_get', timers, monitor, stageMs: 60_000 }).start();
    const seen = [];
    rules.onChange((r) => seen.push(r.routes.orders_get.percent));
    await timers.run(250_000);
    assert.deepEqual(seen, [10, 50, 100]);
    assert.equal(c.state, 'done');
    c.stop();
  });
  it('rolls back when both windows burn faster than the threshold', async () => {
    const timers = new VirtualScheduler(0);
    const rules = new RuleStore(makeRules(), timers);
    const monitor = new BurnRateMonitor({ timers, routes: ['orders_get'], longMs: 60_000, shortMs: 5000 });
    const c = new RolloutController({ rules, scope: 'orders_get', timers, monitor, stageMs: 600_000, evalEveryMs: 1000 }).start();
    feed(timers, monitor, { perSec: 20, seconds: 30 }); // healthy
    timers.setTimeout(() => feed(timers, monitor, { perSec: 20, seconds: 30, failEvery: 4 }), 30_000); // 25% errors
    await timers.run(70_000);
    c.stop();
    const rb = c.events.find((e) => e.action === 'rollback');
    assert.ok(rb, 'rolled back');
    assert.ok(rb.atMs > 30_000 && rb.atMs <= 33_000, `rolled back at ${rb.atMs} ms`);
    assert.equal(rules.current.routes.orders_get.percent, 0);
    assert.equal(c.state, 'rolled_back');
  });
  it('a handful of requests is not enough to fire (minRequests)', async () => {
    const timers = new VirtualScheduler(0);
    const rules = new RuleStore(makeRules(), timers);
    const monitor = new BurnRateMonitor({ timers, routes: ['orders_get'] });
    const c = new RolloutController({ rules, scope: 'orders_get', timers, monitor, minRequests: 20, evalEveryMs: 1000 }).start();
    feed(timers, monitor, { perSec: 1, seconds: 10, failEvery: 2 }); // 50% errors on 10 requests
    await timers.run(11_000);
    c.stop();
    assert.equal(c.state, 'stopped');
  });
  it('with autoRollback off the alert fires but nothing changes', async () => {
    const timers = new VirtualScheduler(0);
    const rules = new RuleStore(makeRules(), timers);
    const monitor = new BurnRateMonitor({ timers, routes: ['orders_get'] });
    const c = new RolloutController({ rules, scope: 'orders_get', timers, monitor, autoRollback: false, evalEveryMs: 1000 }).start();
    feed(timers, monitor, { perSec: 20, seconds: 5, failEvery: 2 });
    await timers.run(5000);
    assert.equal(c.evaluate().firing, true);
    assert.equal(rules.current.routes.orders_get.percent, 1);
    c.stop();
  });
});

async function cutoverWorld(strategy, extra = {}) {
  const { timers, world } = await migrated();
  Object.assign(world.cdc, { pollMs: 50 });
  world.cdc.start();
  const s = localStack(world, timers);
  const writes = [];
  for (let i = 0; i < 100; i++) {
    timers.setTimeout(async () => {
      const r = await s.facade.handle(send('POST', '/orders', orderBody(i), { 'idempotency-key': `w${i}` }));
      writes.push(r);
    }, i * 10);
  }
  let report;
  timers.setTimeout(async () => {
    report = await cutover({ strategy, group: 'orders', facade: s.facade, rules: s.rules, legacy: world.legacy, newStore: world.newStore, cdc: world.cdc, timers, ...extra(world) });
  }, 300);
  await timers.run(3000);
  world.cdc.stop();
  report.reverse?.stop();
  return { timers, world, s, writes, report };
}

describe('cutover', () => {
  it('read-only window: writes in the window get 503, the rest go to new afterwards', async () => {
    const { s, writes, report } = await cutoverWorld('read-only', (world) => ({ verify: () => verifyChecksums({ source: world.legacy, target: world.newStore, table: 'ORD_HDR' }), verifyMs: 200 }));
    const rejected = writes.filter((w) => w.status === 503);
    assert.ok(rejected.length > 0);
    assert.equal(rejected.length, report.writesRejected);
    assert.equal(report.verifiedKeysDiffering, 0);
    assert.equal(s.rules.current.routes.orders_create.mode, 'new');
    assert.equal(writes.filter((w) => w.status === 201).length + rejected.length, 100);
    assert.ok(writes.some((w) => w.headers['x-backend'] === 'new'));
  });
  it('zero-downtime: no write fails; held writes go to new', async () => {
    const { writes, report } = await cutoverWorld('zero-downtime', () => ({}));
    assert.equal(writes.filter((w) => w.status !== 201).length, 0);
    assert.equal(report.writesRejected, 0);
    assert.ok(report.windowMs < 200, `${report.windowMs} ms`);
    assert.ok(writes.some((w) => w.meta.heldMs > 0 && w.headers['x-backend'] === 'new'));
  });
  it('a read-only cutover aborts if verification finds differences', async () => {
    const { s, report } = await cutoverWorld('read-only', () => ({ verify: () => ({ keys: ['o-0000001'] }) }));
    assert.equal(report.aborted, true);
    assert.equal(s.rules.current.routes.orders_create.mode, 'legacy');
  });
  for (const strategy of ['read-only', 'zero-downtime']) {
    it(`the kill switch pressed during a ${strategy} cutover does not leave legacy closed`, async () => {
      const { timers, world } = await migrated();
      world.legacy.put('ORD_HDR', '0000001', world.legacy.get('ORD_HDR', '0000001').value); // CDC has something to wait for
      world.cdc.start();
      const s = localStack(world, timers);
      const t0 = timers.now();
      let report;
      let r;
      timers.setTimeout(async () => {
        report = await cutover({ strategy, group: 'orders', facade: s.facade, rules: s.rules, legacy: world.legacy, newStore: world.newStore, cdc: world.cdc, timers });
      }, 0);
      timers.setTimeout(() => s.rules.setKillSwitch(true), 10);
      timers.setTimeout(async () => {
        r = await s.facade.handle(send('POST', '/orders', orderBody(1)));
      }, 500);
      await timers.run(t0 + 1000);
      world.cdc.stop();
      report.reverse.stop();
      assert.ok(report.windowMs > 10, 'the switch was pressed inside the window');
      assert.deepEqual([r.status, r.headers['x-backend'], r.meta.reason], [201, 'legacy', 'kill_switch']);
    });
  }
  it('reverse sync copies orders created on new back into the monolith', async () => {
    const { timers, world } = await migrated();
    const s = localStack(world, timers, { routes: { orders_create: { mode: 'new' } } });
    const rev = reverseSync({ group: 'orders', newStore: world.newStore, legacy: world.legacy, timers, pollMs: 10 }).start();
    let r;
    timers.setTimeout(async () => {
      r = await s.facade.handle(send('POST', '/orders', orderBody(1), { 'idempotency-key': 'n1' }));
    }, 0);
    await timers.run(timers.now() + 100); // reverse sync polls forever: run a bounded time
    rev.stop();
    const legacyRow = world.legacy.get('ORD_HDR', r.body.id.slice(2));
    assert.equal(legacyRow.value.ORD_NO, r.body.id.slice(2));
    assert.equal(legacyRow.origin, 'sync');
    s.rules.rollback('orders');
    const back = await timers.settle(() => s.facade.handle(get(`/orders/${r.body.id}`)));
    assert.deepEqual([back.status, back.headers['x-backend']], [200, 'legacy']);
  });
  it('waitFor gives up after its timeout', async () => {
    const timers = new VirtualScheduler(0);
    await assert.rejects(timers.settle(() => waitFor(() => false, timers, { timeoutMs: 100, what: 'never' })), /never/);
  });
  it('an unknown strategy is refused', async () => {
    const timers = new VirtualScheduler(0);
    await assert.rejects(cutover({ strategy: 'big-bang', group: 'orders', timers, legacy: { rejectedWrites: 0 } }), RangeError);
  });
});
