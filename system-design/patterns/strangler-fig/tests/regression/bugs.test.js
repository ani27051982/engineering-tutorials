/**
 * Named regressions: each test reproduces one bug a strangler migration
 * really runs into (the name says which), shows the broken behaviour where
 * the lesson keeps it switchable, and pins the fix.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { mappings, parseMoney, parseMoneyFloat } from '../../src/acl.js';
import { VirtualScheduler, mulberry32 } from '../../src/clock.js';
import { cutover, reverseSync } from '../../src/cutover.js';
import { bucketOf } from '../../src/hash.js';
import { buildWorld } from '../../src/index.js';
import { LegacyApp } from '../../src/legacy.js';
import { DualWriter, backfill, driftKeys, repair, verifyChecksums } from '../../src/migration.js';
import { shadowGate } from '../../src/rollout.js';
import { decide, makeRules } from '../../src/rules.js';
import { changeStream, runPartitionedCdc } from '../../src/scaling.js';
import { Shadower } from '../../src/shadow.js';
import { LocalBackend } from '../../src/transport.js';
import { consistencyScenario } from '../../scripts/scenarios.js';
import { get, localStack, migrated, orderBody, orderId, send, stack } from '../helpers.js';

const stripLsn = (backend) => {
  const orig = backend.send.bind(backend);
  backend.send = async (...a) => {
    const r = await orig(...a);
    delete r.headers['x-applied-lsn'];
    delete r.headers['x-source-version'];
    return r;
  };
  return backend;
};

describe('named bug regressions', () => {
  it('bug_shadowed_post_charges_the_card_twice', async () => {
    for (const [writes, doubles] of [['unsafe', 5], ['dry-run', 0]]) {
      const s = await stack({ orders_create: { mode: 'shadow' } }, { shadow: { writes } });
      for (let i = 0; i < 5; i++) {
        await s.timers.settle(async () => (await s.facade.handle(send('POST', '/orders', orderBody(i), { 'idempotency-key': `p${i}` }))).meta.mirror);
      }
      assert.equal(s.world.payments.doubleCharges(), doubles, `writes ${writes}`);
    }
  });

  it('bug_acl_float_parsing_loses_a_cent', async () => {
    assert.equal(parseMoneyFloat('133.95'), 13394);
    assert.equal(parseMoney('133.95'), 13395);
    const { world } = await migrated({ map: mappings({ money: parseMoneyFloat }) });
    const v = verifyChecksums({ source: world.legacy, target: world.newStore, table: 'ORD_HDR' });
    assert.ok(v.keys.length > 0, 'the damage is visible through the correct ACL');
    const fixed = await migrated();
    assert.equal(verifyChecksums({ source: fixed.world.legacy, target: fixed.world.newStore, table: 'ORD_HDR' }).keys.length, 0);
  });

  it('bug_backfill_overwrites_newer_cdc_update', async () => {
    for (const guarded of [false, true]) {
      const timers = new VirtualScheduler(0);
      const world = buildWorld({ timers });
      world.cdc.pollMs = 10;
      world.cdc.startAt(world.legacy.headLsn).start();
      timers.setTimeout(() => {
        const row = world.legacy.get('ORD_HDR', '0000001').value;
        world.legacy.put('ORD_HDR', '0000001', { ...row, ORD_STAT: row.ORD_STAT === 'X' ? 'S' : 'X' });
      }, 5);
      await timers.settle(async () => {
        // Reads every row at t=0, writes them at t=50: CDC applied the update at t=10 in between.
        await backfill({ source: world.legacy, target: world.newStore, table: 'ORD_HDR', timers, workers: 1, chunk: 5000, writeDelayMs: 50, guarded });
        world.cdc.stop();
        await world.cdc.drain();
      });
      assert.equal(driftKeys({ source: world.legacy, target: world.newStore, table: 'ORD_HDR' }), guarded ? 0 : 1, `guarded ${guarded}`);
    }
  });

  it('bug_replication_lag_counted_as_shadow_mismatch', async () => {
    const { timers, world } = await migrated();
    const row = world.legacy.get('ORD_HDR', '0000009').value;
    world.legacy.put('ORD_HDR', '0000009', { ...row, ORD_STAT: row.ORD_STAT === 'O' ? 'S' : 'O' });
    const req = get(`/orders/${orderId(9)}`);
    const legacyRes = await world.legacyApp.handle(req);
    const aware = new Shadower({ backendFor: () => new LocalBackend({ app: world.orders, timers }), timers });
    const blind = new Shadower({ backendFor: () => stripLsn(new LocalBackend({ app: world.orders, timers })), timers });
    assert.equal(await timers.settle(() => aware.mirror({ route: 'orders_get', req, legacyRes, target: 'new' })), 'lag');
    assert.equal(await timers.settle(() => blind.mirror({ route: 'orders_get', req, legacyRes, target: 'new' })), 'mismatch');
  });

  it('bug_write_between_reads_counted_as_shadow_mismatch', async () => {
    // Legacy answered version N; before the shadow read, a write made N+1
    // and CDC applied it, so the new store is ahead, not wrong.
    const { timers, world } = await migrated();
    const req = get('/customers/c-00021');
    const legacyRes = await world.legacyApp.handle(req);
    world.legacy.put('CUST_MST', '00021', { ...world.legacy.get('CUST_MST', '00021').value, EMAIL_ADDR: 'moved@acme.example' });
    await world.cdc.drain();
    const sh = new Shadower({ backendFor: () => new LocalBackend({ app: world.customers, timers }), timers });
    assert.equal(await timers.settle(() => sh.mirror({ route: 'customers_get', req, legacyRes, target: 'new' })), 'lag');
  });

  it('bug_404_without_applied_lsn_counted_as_mismatch', async () => {
    // An order created on legacy that CDC has not copied yet: new says 404.
    const { timers, world } = await migrated();
    const created = await world.legacyApp.handle(send('POST', '/orders', orderBody(3), { 'idempotency-key': 'n404' }));
    const req = get(`/orders/${created.body.id}`);
    const legacyRes = await world.legacyApp.handle(req);
    const aware = new Shadower({ backendFor: () => new LocalBackend({ app: world.orders, timers }), timers });
    const blind = new Shadower({ backendFor: () => stripLsn(new LocalBackend({ app: world.orders, timers })), timers });
    assert.equal(await timers.settle(() => aware.mirror({ route: 'orders_get', req, legacyRes, target: 'new' })), 'lag');
    assert.equal(await timers.settle(() => blind.mirror({ route: 'orders_get', req, legacyRes, target: 'new' })), 'mismatch');
  });

  it('bug_new_salt_per_stage_moves_users_back_to_legacy', () => {
    const users = Array.from({ length: 5000 }, (_, i) => `u${i}`);
    const on = (salt, p) => new Set(users.filter((u) => bucketOf(u, salt) < p * 100));
    const fixed10 = on('orders:m1', 10);
    const fixed50 = on('orders:m1', 50);
    assert.equal([...fixed10].filter((u) => !fixed50.has(u)).length, 0);
    const salted10 = on('orders:m1:stage-10', 10);
    const salted50 = on('orders:m1:stage-50', 50);
    const movedBack = [...salted10].filter((u) => !salted50.has(u)).length;
    assert.ok(movedBack > salted10.size * 0.3, `${movedBack} of ${salted10.size} users went back to legacy`);
  });

  it('bug_random_routing_breaks_stickiness', () => {
    const rules = makeRules({ routes: { orders_get: { mode: 'canary', percent: 10 } } });
    const rand = mulberry32(5);
    let randomFlips = 0;
    let hashFlips = 0;
    for (let u = 0; u < 500; u++) {
      const r = new Set(Array.from({ length: 10 }, () => (rand() < 0.1 ? 'new' : 'legacy')));
      const h = new Set(Array.from({ length: 10 }, (_, i) => decide(rules, 'orders_get', { userId: `u${u}`, requestId: `r${i}` }).backend));
      if (r.size > 1) randomFlips++;
      if (h.size > 1) hashFlips++;
    }
    assert.ok(randomFlips > 250);
    assert.equal(hashFlips, 0);
  });

  it('bug_post_retried_on_legacy_after_new_timeout_charges_twice', async () => {
    // New is slow (1 s) but does charge; the facade gives up after 100 ms.
    const s = await stack({ orders_create: { mode: 'new' } }, { latencyMs: { legacy: 15, new: 1000 }, facade: { timeoutMs: { legacy: 2000, new: 100 } } });
    const req = send('POST', '/orders', orderBody(1), { 'idempotency-key': 'buy-1' });
    const r = await s.timers.settle(() => s.facade.handle(req));
    assert.deepEqual([r.status, r.headers['x-backend']], [504, 'new']);
    assert.equal(s.world.payments.charges.length, 1, 'new charged once; the facade did not retry on legacy');
    // What a retry on legacy would have done:
    await s.timers.settle(() => s.backends.legacy.send(req));
    assert.equal(s.world.payments.doubleCharges(), 1);
  });

  it('bug_shadow_call_on_critical_path_adds_latency', async () => {
    const lat = {};
    for (const shadowSync of [true, false]) {
      const s = await stack({ orders_get: { mode: 'shadow' } }, { latencyMs: { legacy: 15, new: 500 }, facade: { shadowSync } });
      const t0 = s.timers.now();
      let doneAt;
      s.timers.setTimeout(async () => {
        await s.facade.handle(get(`/orders/${orderId(2)}`));
        doneAt = s.timers.now();
      }, 0);
      await s.timers.run();
      lat[shadowSync] = doneAt - t0;
    }
    assert.deepEqual([lat.true, lat.false], [515, 15]);
  });

  it('bug_dual_write_loses_second_write', async () => {
    const timers = new VirtualScheduler(0);
    const world = buildWorld({ timers });
    await timers.settle(() => backfill({ source: world.legacy, target: world.newStore, table: 'ORD_HDR', timers }));
    const dw = new DualWriter({ legacy: world.legacy, target: world.newStore, timers, rand: mulberry32(2), failRate: 0.1 });
    await timers.settle(async () => {
      for (let i = 1; i <= 100; i++) {
        const k = String(i).padStart(7, '0');
        const row = world.legacy.get('ORD_HDR', k).value;
        await dw.write('ORD_HDR', k, { ...row, ORD_STAT: row.ORD_STAT === 'X' ? 'S' : 'X' });
      }
    });
    assert.ok(dw.stats.secondWritesLost > 0);
    assert.equal(verifyChecksums({ source: world.legacy, target: world.newStore, table: 'ORD_HDR' }).keys.length, dw.stats.secondWritesLost);
    // With CDC the same 100 writes cannot be lost: they are read from the log.
    const { world: w2 } = await migrated();
    for (let i = 1; i <= 100; i++) {
      const k = String(i).padStart(7, '0');
      const row = w2.legacy.get('ORD_HDR', k).value;
      w2.legacy.put('ORD_HDR', k, { ...row, ORD_STAT: row.ORD_STAT === 'X' ? 'S' : 'X' });
    }
    await w2.cdc.drain();
    assert.equal(verifyChecksums({ source: w2.legacy, target: w2.newStore, table: 'ORD_HDR' }).keys.length, 0);
  });

  it('bug_repartition_without_barrier_reorders_keys', async () => {
    const stream = changeStream({ events: 6000 });
    const bad = await runPartitionedCdc({ stream, partitions: 4, applyMs: 2.5, repartition: { atMs: 1500, partitions: 8, barrier: false }, guarded: false });
    const good = await runPartitionedCdc({ stream, partitions: 4, applyMs: 2.5, repartition: { atMs: 1500, partitions: 8, barrier: true }, guarded: false });
    assert.ok(bad.reordered > 0 && bad.wrongFinal > 0, `${bad.reordered} reordered, ${bad.wrongFinal} wrong`);
    assert.deepEqual([good.reordered, good.wrongFinal], [0, 0]);
  });

  it('bug_rollback_after_cutover_loses_writes_made_on_new', async () => {
    for (const withSync of [false, true]) {
      const { timers, world } = await migrated();
      const s = localStack(world, timers, { routes: { orders_create: { mode: 'new' } } });
      const rev = withSync ? reverseSync({ group: 'orders', newStore: world.newStore, legacy: world.legacy, timers, pollMs: 10 }).start() : null;
      let created;
      timers.setTimeout(async () => {
        created = await s.facade.handle(send('POST', '/orders', orderBody(4), { 'idempotency-key': `rb-${withSync}` }));
      }, 0);
      await timers.run(100);
      rev?.stop();
      s.rules.rollback('orders');
      const r = await timers.settle(() => s.facade.handle(get(`/orders/${created.body.id}`)));
      assert.equal(r.status, withSync ? 200 : 404, `reverse sync ${withSync}`);
    }
  });

  it('bug_stale_read_after_own_write_without_token', async () => {
    const s = await stack({ customers_get: { mode: 'new' } });
    const w = await s.timers.settle(() => s.facade.handle(send('PUT', '/customers/c-00005', { email: 'mine@acme.example' })));
    const without = await s.timers.settle(() => s.facade.handle(get('/customers/c-00005')));
    const withToken = await s.timers.settle(() => s.facade.handle(get('/customers/c-00005', { 'x-min-lsn': w.headers['x-min-lsn'] })));
    assert.notEqual(without.body.email, 'mine@acme.example');
    assert.equal(withToken.body.email, 'mine@acme.example');
  });

  it('bug_per_user_write_routing_diverges_stores', async () => {
    const { twoWriters } = await consistencyScenario();
    assert.equal(twoWriters[0].diverged, true, 'per user: two systems take writes for one customer');
    assert.equal(twoWriters[1].diverged, false, 'per tenant: one system per customer');
  });

  it('bug_order_id_in_metric_labels', async () => {
    const s = await stack({ orders_get: { mode: 'canary', percent: 50 } });
    for (let i = 1; i <= 300; i++) await s.timers.settle(() => s.facade.handle(get(`/orders/${orderId(i)}`, { 'x-user-id': `u${i}` })));
    const text = s.registry.render();
    assert.doesNotMatch(text, /o-\d{7}/);
    const series = text.split('\n').filter((l) => l.startsWith('facade_requests_total{'));
    assert.ok(series.length <= 5 * 2 * 4, `${series.length} series for 300 orders`);
  });

  it('bug_cdc_poison_row_stops_the_stream', async () => {
    const { world } = await migrated();
    world.legacy.put('ORD_HDR', '0000010', { ...world.legacy.get('ORD_HDR', '0000010').value, ORD_STAT: 'Q' });
    const row = world.legacy.get('ORD_HDR', '0000011').value;
    world.legacy.put('ORD_HDR', '0000011', { ...row, ORD_STAT: row.ORD_STAT === 'X' ? 'S' : 'X' });
    await world.cdc.drain();
    assert.equal(world.cdc.stats.deadLettered, 1);
    assert.equal(world.cdc.lagEvents(), 0, 'the stream moved past the poison row');
    assert.equal(world.newStore.get('orders', 'o-0000011').sourceVersion, world.legacy.get('ORD_HDR', '0000011').version);
  });

  it('bug_null_column_kills_the_cdc_stream', async () => {
    const { world } = await migrated();
    world.legacy.put('CUST_MST', '00010', { ...world.legacy.get('CUST_MST', '00010').value, NM_LAST: null });
    world.legacy.put('CUST_MST', '00011', { ...world.legacy.get('CUST_MST', '00011').value, EMAIL_ADDR: 'next@acme.example' });
    await world.cdc.drain();
    assert.equal(world.cdc.stats.deadLettered, 1);
    assert.match(world.cdc.deadLetters[0].error, /NM_LAST is null/);
    assert.equal(world.newStore.get('customers', 'c-00011').value.email, 'next@acme.example');
  });

  it('bug_repair_stops_at_a_poison_row', async () => {
    const { world } = await migrated();
    world.legacy.put('ORD_HDR', '0000010', { ...world.legacy.get('ORD_HDR', '0000010').value, ORD_STAT: 'Q' });
    await world.cdc.drain();
    world.newStore.put('orders', 'o-0000900', { ...world.newStore.get('orders', 'o-0000900').value, totalCents: 1 });
    const check = () => verifyChecksums({ source: world.legacy, target: world.newStore, table: 'ORD_HDR' }).keys;
    assert.deepEqual(check(), ['o-0000010', 'o-0000900']);
    assert.equal(repair({ source: world.legacy, target: world.newStore, table: 'ORD_HDR', keys: check() }), 1);
    assert.deepEqual(check(), ['o-0000010'], 'only the row nobody can translate is left');
  });

  it('bug_cdc_replay_undoes_a_write_confirmed_by_new', async () => {
    const { timers, world } = await migrated();
    Object.assign(world.cdc, { checkpointEvery: 50, batch: 2 });
    const open = world.legacy.keys('ORD_HDR').find((k) => world.legacy.get('ORD_HDR', k).value.ORD_STAT === 'O');
    world.legacy.put('ORD_HDR', open, { ...world.legacy.get('ORD_HDR', open).value });
    for (let i = 1; i <= 3; i++) world.legacy.put('CUST_MST', `0000${i}`, world.legacy.get('CUST_MST', `0000${i}`).value);
    await world.cdc.step(); // the order's change is applied, the checkpoint is still before it
    const s = localStack(world, timers, { routes: { orders_get: { mode: 'new' }, orders_cancel: { mode: 'new' } } });
    const cancelled = await timers.settle(() => s.facade.handle(send('POST', `/orders/o-${open}/cancel`)));
    assert.deepEqual([cancelled.status, cancelled.headers['x-backend']], [200, 'new']);
    world.cdc.crash();
    await world.cdc.drain();
    assert.ok(world.cdc.stats.duplicate >= 1, 'the change was read a second time');
    await backfill({ source: world.legacy, target: world.newStore, table: 'ORD_HDR', timers }); // and once more by a backfill
    assert.equal(world.newStore.get('orders', `o-${open}`).value.status, 'cancelled');
  });

  for (const [strategy, how, slowMs, timeoutMs] of [['read-only', 'a write still in flight at the flip', 900, 2000], ['zero-downtime', 'a write the facade gave up on', 900, 100]]) {
    it(`bug_late_legacy_write_overwrites_new_after_cutover (${strategy}: ${how})`, async () => {
      const { timers, world } = await migrated();
      world.cdc.start();
      const slow = (req) => (req.body?.email === 'first@acme.example' ? slowMs : 15);
      const s = localStack(world, timers, { latencyMs: { legacy: slow, new: 6 }, facade: { timeoutMs: { legacy: timeoutMs, new: 800 } } });
      const put = (email) => s.facade.handle(send('PUT', '/customers/c-00005', { email }));
      let first;
      let second;
      let report;
      const t0 = timers.now();
      timers.setTimeout(async () => { first = await put('first@acme.example'); }, 0);
      timers.setTimeout(async () => {
        report = await cutover({ strategy, group: 'customers', facade: s.facade, rules: s.rules, legacy: world.legacy, newStore: world.newStore, cdc: world.cdc, timers });
      }, 10);
      timers.setTimeout(async () => { second = await put('second@acme.example'); }, 400);
      await timers.run(t0 + 3000);
      assert.deepEqual([second.status, second.headers['x-backend']], [200, 'new']);
      assert.equal(first.status, strategy === 'read-only' ? 503 : 504, 'the late write is refused, not half accepted');
      assert.equal(world.newStore.get('customers', 'c-00005').value.email, 'second@acme.example');
      assert.equal(world.legacy.get('CUST_MST', '00005').value.EMAIL_ADDR, 'second@acme.example', 'reverse sync still writes');
      if (strategy === 'read-only') assert.equal(report.writesRejected, 1, 'the report counts the late write');
      // A rollback gives writes back to the monolith.
      s.rules.rollback('customers', 'after cutover');
      timers.setTimeout(async () => { first = await put('third@acme.example'); }, 0);
      await timers.run(t0 + 4000);
      assert.deepEqual([first.status, first.headers['x-backend']], [200, 'legacy']);
      assert.equal(world.newStore.get('customers', 'c-00005').value.email, 'third@acme.example');
      world.cdc.stop();
      report.reverse.stop();
    });
  }

  it('bug_repeated_post_with_the_same_key_charges_twice', async () => {
    for (const mode of ['legacy', 'new']) {
      const s = await stack({ orders_create: { mode } });
      const post = (body, key, user = 'u1') => s.timers.settle(() => s.facade.handle(send('POST', '/orders', body, { 'x-user-id': user, 'idempotency-key': key })));
      const first = await post(orderBody(1), 'buy-1');
      const again = await post(orderBody(1), 'buy-1');
      assert.deepEqual([again.status, again.body, again.headers['idempotent-replayed']], [201, first.body, 'true'], mode);
      assert.equal(s.world.payments.charges.length, 1);
      assert.equal((await post(orderBody(2), 'buy-1')).status, 422, 'the key belongs to the first body');
      assert.notEqual((await post(orderBody(1), 'buy-1', 'u2')).body.id, first.body.id, 'another user may use the same key');
      assert.equal(s.world.payments.charges.length, 2);
    }
  });

  it('bug_checkpoint_stays_behind_on_a_quiet_stream', async () => {
    const { timers, world } = await migrated();
    world.cdc.checkpointEvery = 50;
    const s = localStack(world, timers, { routes: { customers_get: { mode: 'new' } } });
    const w = await timers.settle(() => s.facade.handle(send('PUT', '/customers/c-00005', { email: 'mine@acme.example' })));
    await world.cdc.drain();
    const r = await timers.settle(() => s.facade.handle(get('/customers/c-00005', { 'x-min-lsn': w.headers['x-min-lsn'] })));
    assert.deepEqual([r.headers['x-backend'], r.body.email], ['new', 'mine@acme.example'], 'the change is applied, so new may answer');
  });

  it('bug_candidate_that_never_answers_passes_the_shadow_gate', () => {
    assert.equal(shadowGate({ compared: 0, mismatches: 0, errors: 500 }), false);
    assert.equal(shadowGate({ compared: 400, mismatches: 0, errors: 100 }), false, 'a fifth of the calls failed');
    assert.equal(shadowGate({ compared: 20, mismatches: 0, errors: 0 }), false, 'too few answers');
    assert.equal(shadowGate({ compared: 500, mismatches: 6, errors: 0 }), false);
    assert.equal(shadowGate({ compared: 500, mismatches: 4, errors: 1 }), true);
  });

  it('bug_tenant_named_constructor_picks_no_backend', async () => {
    const s = await stack({ orders_get: { mode: 'canary', percent: 0, tenants: { stark: 'new' } } });
    for (const tenant of ['constructor', '__proto__', 'toString']) {
      const r = await s.timers.settle(() => s.facade.handle(get(`/orders/${orderId(1)}`, { 'x-tenant-id': tenant })));
      assert.deepEqual([r.status, r.headers['x-backend'], r.meta.reason], [200, 'legacy', 'not_in_canary'], tenant);
    }
  });

  it('bug_lag_on_a_shadowed_write_counted_as_mismatch', async () => {
    const s = await stack({ orders_cancel: { mode: 'shadow' }, customers_update: { mode: 'shadow' } });
    const result = (req) => s.timers.settle(async () => (await s.facade.handle(req)).meta.mirror);
    const created = await s.timers.settle(() => s.facade.handle(send('POST', '/orders', orderBody(1))));
    assert.equal(await result(send('POST', `/orders/${created.body.id}/cancel`)), 'lag', 'new does not have the order yet');
    await result(send('PUT', '/customers/c-00007', { email: 'one@acme.example' }));
    assert.equal(await result(send('PUT', '/customers/c-00007', { firstName: 'Mia' })), 'lag', 'new still has the old email');
    // The cancel itself can reach new before its mirror does: 409 there, and new is ahead, not wrong.
    await s.world.cdc.drain();
    const again = await s.timers.settle(() => s.facade.handle(send('POST', '/orders', orderBody(2))));
    await s.world.cdc.drain();
    const legacyRes = await s.world.legacyApp.handle(send('POST', `/orders/${again.body.id}/cancel`));
    await s.world.cdc.drain();
    const req = send('POST', `/orders/${again.body.id}/cancel`, undefined, {});
    assert.equal(await s.timers.settle(() => s.shadower.mirror({ route: 'orders_cancel', req, legacyRes, target: 'new' })), 'lag');
    // With the stores in step a wrong answer is still a mismatch.
    s.world.newStore.put('customers', 'c-00009', { ...s.world.newStore.get('customers', 'c-00009').value, tenant: 'nobody' });
    assert.equal(await result(send('PUT', '/customers/c-00009', { email: 'nine@acme.example' })), 'mismatch');
  });

  it('bug_legacy_restart_after_reverse_sync_has_no_order_numbers_left', async () => {
    const { timers, world } = await migrated();
    const row = world.legacy.get('ORD_HDR', '0000001').value;
    world.legacy.put('ORD_HDR', '5000000', { ...row, ORD_NO: '5000000' }, { origin: 'sync', sourceVersion: 1 });
    const restarted = new LegacyApp({ store: world.legacy, timers, effects: world.legacyApp.effects });
    const r = await restarted.handle(send('POST', '/orders', orderBody(1)));
    assert.deepEqual([r.status, r.body.id], [201, 'o-0002001']);
  });
});
