/**
 * The routing facade (headers, read-your-writes tokens, fallbacks, the
 * write gate) and the shadower (off the critical path, bounded, no side
 * effects, lag is not a mismatch).
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { Shadower, readDifferentVersions } from '../../src/shadow.js';
import { LocalBackend } from '../../src/transport.js';
import { get, localStack, migrated, orderBody, orderId, send, stack } from '../helpers.js';

const sum = (registry, name, filter = {}) => {
  let n = 0;
  for (const line of registry.render().split('\n')) {
    if (!line.startsWith(`${name}{`)) continue;
    if (Object.entries(filter).every(([k, v]) => line.includes(`${k}="${v}"`))) n += Number(line.slice(line.lastIndexOf(' ') + 1));
  }
  return n;
};

describe('Facade routing', () => {
  it('answers from the chosen backend and says so in headers', async () => {
    const s = await stack({ orders_get: { mode: 'new' } });
    const r = await s.timers.settle(() => s.facade.handle(get(`/orders/${orderId(42)}`, { 'x-user-id': 'ana' })));
    assert.equal(r.status, 200);
    assert.equal(r.body.id, orderId(42));
    assert.equal(r.body.servedBy, 'orders-svc');
    assert.deepEqual([r.headers['x-backend'], r.headers['x-route'], r.headers['x-rule-version'], r.headers['x-request-id']], ['new', 'orders_get', '1', 'req-1']);
    for (const h of ['x-applied-lsn', 'x-source-version', 'x-record-lsn']) assert.equal(r.headers[h], undefined, `${h} is internal`);
  });
  it('keeps the caller\'s request id', async () => {
    const s = await stack();
    const r = await s.timers.settle(() => s.facade.handle(get(`/orders/${orderId(1)}`, { 'x-request-id': 'abc-123' })));
    assert.equal(r.headers['x-request-id'], 'abc-123');
  });
  it('unknown paths are 404 and wrong methods 405, from the facade itself', async () => {
    const s = await stack();
    assert.equal((await s.facade.handle(get('/invoices/1'))).status, 404);
    assert.equal((await s.facade.handle(send('DELETE', `/orders/${orderId(1)}`))).status, 405);
    assert.equal(s.backends.legacy.sent, 0);
  });
  it('an unknown order is a 404 from the backend, with the same body on both sides', async () => {
    const s = await stack({ orders_get: { mode: 'shadow' } });
    const r = await s.timers.settle(async () => {
      const x = await s.facade.handle(get('/orders/o-0009999'));
      await x.meta.mirror;
      return x;
    });
    assert.equal(r.status, 404);
    assert.equal(s.shadower.statsOf('orders_get').match, 1);
  });
  it('a write on legacy returns a read-your-writes token; a read on new with a newer token goes to legacy', async () => {
    const s = await stack({ customers_get: { mode: 'new' } });
    const w = await s.timers.settle(() => s.facade.handle(send('PUT', '/customers/c-00042', { email: 'ana.new@initech.example' })));
    assert.equal(w.headers['x-backend'], 'legacy');
    const token = w.headers['x-min-lsn'];
    assert.ok(Number(token) > 0);
    const stale = await s.timers.settle(() => s.facade.handle(get('/customers/c-00042')));
    assert.equal(stale.headers['x-backend'], 'new');
    assert.notEqual(stale.body.email, 'ana.new@initech.example', 'without the token: the anomaly');
    const fresh = await s.timers.settle(() => s.facade.handle(get('/customers/c-00042', { 'x-min-lsn': token })));
    assert.deepEqual([fresh.headers['x-backend'], fresh.meta.reason, fresh.body.email], ['legacy', 'rw_token', 'ana.new@initech.example']);
    await s.world.cdc.drain();
    const later = await s.timers.settle(() => s.facade.handle(get('/customers/c-00042', { 'x-min-lsn': token })));
    assert.deepEqual([later.headers['x-backend'], later.body.email], ['new', 'ana.new@initech.example']);
    assert.equal(sum(s.registry, 'facade_stale_reads_prevented_total'), 1);
  });
});

describe('Facade fallback and the write gate', () => {
  it('a read whose new backend is down falls back to legacy', async () => {
    const s = await stack({ orders_get: { mode: 'new' } }, { faults: (name) => () => (name === 'orders-svc' ? 'unavailable' : null) });
    const r = await s.timers.settle(() => s.facade.handle(get(`/orders/${orderId(7)}`)));
    assert.deepEqual([r.status, r.headers['x-backend']], [200, 'legacy']);
    assert.equal(sum(s.registry, 'facade_fallbacks_total', { reason: 'unavailable' }), 1);
  });
  it('a read that times out on new falls back too, within the new timeout plus legacy time', async () => {
    const s = await stack({ orders_get: { mode: 'new' } }, { faults: (name) => () => (name === 'orders-svc' ? 'hang' : null), facade: { timeoutMs: { legacy: 2000, new: 100 } } });
    const t0 = s.timers.now();
    const r = await s.timers.settle(() => s.facade.handle(get(`/orders/${orderId(7)}`)));
    assert.equal(r.headers['x-backend'], 'legacy');
    assert.ok(s.timers.now() - t0 <= 100 + 15 + 1);
  });
  it('a plain 500 from new is not retried on legacy (it is an answer, not an outage)', async () => {
    const { timers, world } = await migrated();
    world.orders.bugs.eurCrash = true;
    const eur = world.legacy.keys('ORD_HDR').find((k) => world.legacy.get('ORD_HDR', k).value.CURR_CD === 'EUR');
    const s = localStack(world, timers, { routes: { orders_get: { mode: 'new' } } });
    const r = await timers.settle(() => s.facade.handle(get(`/orders/o-${eur}`)));
    assert.deepEqual([r.status, r.headers['x-backend']], [500, 'new']);
  });
  it('rollback with the kill switch is instant for the next request', async () => {
    const s = await stack({ orders_get: { mode: 'new' } });
    s.rules.setKillSwitch(true);
    const r = await s.timers.settle(() => s.facade.handle(get(`/orders/${orderId(3)}`)));
    assert.deepEqual([r.headers['x-backend'], r.meta.reason, r.headers['x-rule-version']], ['legacy', 'kill_switch', '2']);
  });
  it('holdWrites holds a group\'s writes and lets reads through', async () => {
    const s = await stack();
    const release = s.facade.holdWrites('orders');
    let wrote = null;
    let read = null;
    s.timers.setTimeout(async () => {
      wrote = await s.facade.handle(send('POST', '/orders', orderBody(1), { 'idempotency-key': 'k1' }));
    }, 0);
    s.timers.setTimeout(async () => {
      read = await s.facade.handle(get(`/orders/${orderId(1)}`));
    }, 0);
    await s.timers.run(200);
    assert.equal(wrote, null);
    assert.equal(read.status, 200);
    release();
    await s.timers.run(400);
    assert.equal(wrote.status, 201);
    assert.equal(wrote.meta.heldMs, 200);
  });
});

describe('Shadower', () => {
  it('the user gets the legacy answer at legacy speed; the mirror runs afterwards', async () => {
    const s = await stack({ orders_get: { mode: 'shadow' } }, { latencyMs: { legacy: 15, new: 500 } });
    const t0 = s.timers.now();
    let doneAt;
    s.timers.setTimeout(async () => {
      await s.facade.handle(get(`/orders/${orderId(9)}`));
      doneAt = s.timers.now();
    }, 0);
    await s.timers.run();
    assert.equal(doneAt - t0, 15);
    assert.equal(s.shadower.statsOf('orders_get').match, 1);
  });
  it('the mirror is sent only after the caller has the answer in hand', async () => {
    const s = await stack({ orders_get: { mode: 'shadow' } });
    let sentWhenAnswered = null;
    await s.timers.settle(async () => {
      const r = await s.facade.handle(get(`/orders/${orderId(9)}`));
      sentWhenAnswered = s.backends.new.orders.sent;
      await r.meta.mirror;
    });
    assert.deepEqual([sentWhenAnswered, s.backends.new.orders.sent], [0, 1]);
  });
  it('drops mirrors beyond maxInFlight instead of queueing them', async () => {
    const s = await stack({ orders_get: { mode: 'shadow' } }, { latencyMs: { legacy: 1, new: 1000 }, shadow: { maxInFlight: 4 } });
    for (let i = 1; i <= 10; i++) s.timers.setTimeout(() => s.facade.handle(get(`/orders/${orderId(i)}`)), i);
    await s.timers.run();
    const st = s.shadower.statsOf('orders_get');
    assert.deepEqual([st.mirrored, st.dropped], [4, 6]);
  });
  for (const [writes, charges, doubles, phantom] of [['dry-run', 10, 0, 0], ['unsafe', 20, 10, 10], ['off', 10, 0, 0]]) {
    it(`shadowed POST /orders with writes ${writes}: ${charges} charges for 10 orders`, async () => {
      const s = await stack({ orders_create: { mode: 'shadow' } }, { shadow: { writes } });
      const before = s.world.newStore.size('orders');
      for (let i = 0; i < 10; i++) {
        await s.timers.settle(async () => {
          const r = await s.facade.handle(send('POST', '/orders', orderBody(i), { 'idempotency-key': `k${i}` }));
          await r.meta.mirror;
        });
      }
      assert.equal(s.world.payments.charges.length, charges);
      assert.equal(s.world.payments.doubleCharges(), doubles);
      assert.equal(s.world.newStore.size('orders') - before, phantom);
    });
  }
  it('a difference while CDC has not applied the change is lag, not a mismatch', async () => {
    const { timers, world } = await migrated();
    const row = world.legacy.get('ORD_HDR', '0000005').value;
    world.legacy.put('ORD_HDR', '0000005', { ...row, ORD_STAT: row.ORD_STAT === 'O' ? 'S' : 'O' });
    const sh = new Shadower({ backendFor: () => new LocalBackend({ app: world.orders, timers }), timers });
    const req = get(`/orders/${orderId(5)}`);
    const legacyRes = await world.legacyApp.handle(req);
    assert.equal(await timers.settle(() => sh.mirror({ route: 'orders_get', req, legacyRes, target: 'new' })), 'lag');
    await world.cdc.drain();
    const now = await world.legacyApp.handle(req);
    assert.equal(await timers.settle(() => sh.mirror({ route: 'orders_get', req, legacyRes: now, target: 'new' })), 'match');
  });
  it('readDifferentVersions: behind or ahead of the legacy answer', () => {
    const legacy = { headers: { 'x-record-lsn': '10', 'x-record-version': '3' } };
    assert.equal(readDifferentVersions(legacy, { headers: { 'x-applied-lsn': '9', 'x-source-version': '2' } }), true);
    assert.equal(readDifferentVersions(legacy, { headers: { 'x-applied-lsn': '12', 'x-source-version': '4' } }), true);
    assert.equal(readDifferentVersions(legacy, { headers: { 'x-applied-lsn': '12', 'x-source-version': '3' } }), false);
  });
  it('a real difference is a mismatch, with a sample for GET /admin/shadow', async () => {
    const { timers, world } = await migrated();
    world.orders.bugs.eurCrash = true;
    const eur = world.legacy.keys('ORD_HDR').find((k) => world.legacy.get('ORD_HDR', k).value.CURR_CD === 'EUR');
    const sh = new Shadower({ backendFor: () => new LocalBackend({ app: world.orders, timers }), timers });
    const req = get(`/orders/o-${eur}`, { 'x-request-id': 'r-1' });
    assert.equal(await timers.settle(async () => sh.mirror({ route: 'orders_get', req, legacyRes: await world.legacyApp.handle(req), target: 'new' })), 'mismatch');
    assert.equal(sh.report().samples[0].diffs[0].path, '$status');
    assert.equal(sh.mismatchRatio(), 1);
  });
});
