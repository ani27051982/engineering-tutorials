/**
 * One shop instance in each mode: login and auth, the cart and its
 * versions, the sliding window, uploads, the cron modes, fan-out, the
 * price cache, config, logout with tokens, and what happens when the
 * store is down (503, limiter fails open, stale config kept).
 *
 * Author: Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { basePrice, ReminderSink, slidingWindow, STATEFUL, STATELESS, STATELESS_TOKENS, writeConfig } from '../../src/app.js';
import { newCtx, StoreUnavailable } from '../../src/store.js';
import { single, world } from '../helpers.js';

describe('slidingWindow', () => {
  it('allows `limit` in a window, then weighs the previous window by its overlap', () => {
    let s;
    let ok = 0;
    for (let i = 0; i < 30; i++) {
      const r = slidingWindow(s, 1000 + i, 20, 10_000);
      s = r.state;
      if (r.allowed) ok++;
    }
    assert.equal(ok, 20);
    // Halfway through the next window, half of the previous 20 still count.
    const r = slidingWindow(s, 15_000, 20, 10_000);
    assert.equal(r.estimate, 20 * 0.5 + 0 + 1);
    assert.equal(r.allowed, true);
    // Two windows later nothing is left.
    assert.equal(slidingWindow(s, 30_000, 20, 10_000).estimate, 1);
  });
});

describe('ShopInstance', () => {
  for (const [name, options] of [['stateful', STATEFUL], ['stateless', STATELESS], ['tokens', STATELESS_TOKENS]]) {
    it(`${name}: login, add, read, checkout on one instance`, () => {
      const { call, login } = single(options);
      const s = login();
      assert.ok(s.length >= 22);
      assert.equal(call({ method: 'GET', path: '/whoami', session: s }).body.user, 'ann');
      const add = call({ method: 'POST', path: '/cart/items', body: { sku: 'sku-1' }, session: s });
      assert.equal(add.status, 200);
      if (options.cart === 'store') assert.ok(add.cartVersion > 0);
      call({ method: 'POST', path: '/cart/items', body: { sku: 'sku-1' }, session: s });
      assert.deepEqual(call({ method: 'GET', path: '/cart', session: s, cartVersion: add.cartVersion }).body.items, ['sku-1']);
      const ck = call({ method: 'POST', path: '/checkout', session: s });
      assert.deepEqual(ck.body.ordered, ['sku-1']);
      assert.match(ck.body.order, /^[A-Za-z0-9_-]{22}$/);
      assert.equal(call({ method: 'POST', path: '/checkout', session: s }).status, 409);
    });
  }

  it('rejects bad input (400), no session (401), unknown routes (404), non-admin price changes (403)', () => {
    const { call, login } = single();
    const s = login();
    assert.equal(call({ method: 'POST', path: '/login', body: { user: 'Bad User' } }).status, 400);
    assert.equal(call({ method: 'GET', path: '/cart' }).status, 401);
    assert.equal(call({ method: 'GET', path: '/cart', session: 'x'.repeat(65) }).status, 401);
    assert.equal(call({ method: 'POST', path: '/cart/items', body: { sku: 'nope' }, session: s }).status, 400);
    assert.equal(call({ method: 'GET', path: '/nope', session: s }).status, 404);
    assert.equal(call({ method: 'PUT', path: '/products/sku-1', body: { price: 5 } }).status, 403);
    assert.equal(call({ method: 'GET', path: '/products/sku-1' }).body.price, basePrice('sku-1'));
  });

  it('store sessions: logout deletes the session everywhere', () => {
    const { call, login, store } = single(STATELESS);
    const s = login();
    assert.ok(store.view({ hops: 0, storeMs: 0, batchDepth: 0 }).get(`sess:${s}`));
    call({ method: 'POST', path: '/logout', session: s });
    assert.equal(call({ method: 'GET', path: '/whoami', session: s }).status, 401);
  });

  it('tokens with a deny list in the store: logout revokes; without a deny list it cannot', () => {
    const a = single({ ...STATELESS_TOKENS, denyList: 'store' });
    const s = a.login();
    assert.equal(a.call({ method: 'POST', path: '/logout', session: s }).body.revoked, true);
    assert.equal(a.call({ method: 'GET', path: '/whoami', session: s }).status, 401);
    assert.equal(a.inst.counts.sessions.revoked, 1);
    const b = single({ ...STATELESS_TOKENS, denyList: 'none' });
    const t = b.login();
    assert.equal(b.call({ method: 'POST', path: '/logout', session: t }).body.revoked, false);
    assert.equal(b.call({ method: 'GET', path: '/whoami', session: t }).status, 200);
  });

  it('rate limit: 20 per 10 s per IP, then 429', () => {
    const { inst } = single();
    const codes = Array.from({ length: 25 }, () => inst.handle({ method: 'GET', path: '/products/sku-1', ip: '1.2.3.4' }).status);
    assert.equal(codes.filter((c) => c === 200).length, 20);
    assert.equal(codes.at(-1), 429);
    assert.equal(inst.counts.rateLimited, 5);
  });

  it('uploads: stored and read back by the owner only', () => {
    const { call, login } = single();
    const s = login('ann');
    const o = login('bob');
    const up = call({ method: 'POST', path: '/uploads', body: { name: 'a.txt', content: 'hello' }, session: s });
    assert.equal(up.status, 201);
    assert.equal(call({ method: 'GET', path: `/uploads/${up.body.id}`, session: s }).body.content, 'hello');
    assert.equal(call({ method: 'GET', path: `/uploads/${up.body.id}`, session: o }).status, 404);
    assert.equal(call({ method: 'GET', path: '/uploads/..%2F', session: s }).status, 400);
    assert.equal(call({ method: 'POST', path: '/uploads', body: { content: 'x'.repeat(70_000) }, session: s }).status, 413);
  });

  it('config: external reads the new version within the cache TTL, baked never does', () => {
    for (const [config, want] of [['external', 2], ['baked', 1]]) {
      const { call, store, clock, inst } = single({ ...STATELESS, config });
      writeConfig(store, { version: 2, rateLimit: 5 });
      clock.run(clock.now() + 5_000);
      call({ method: 'GET', path: '/products/sku-1' });
      assert.equal(inst.cfg.version, want, config);
    }
  });

  it('store down: 503 for anything that needs the store; the limiter fails open; config stays', () => {
    const { call, login, store, clock, inst } = single(STATELESS);
    const s = login();
    clock.run(clock.now() + 6_000);
    store.setDown(null, true);
    assert.equal(call({ method: 'GET', path: '/cart', session: s }).status, 503);
    assert.ok(inst.counts.rateLimitFailOpen >= 1);
    assert.ok(inst.counts.staleConfig >= 1);
    assert.equal(inst.cfg.version, 1);
    assert.equal(inst.counts.storeErrors, 1);
    store.setDown(null, false);
    assert.equal(call({ method: 'GET', path: '/cart', session: s }).status, 200);
  });

  it('GET /cart says where it was read from, also when the cart is empty', () => {
    const { call, login } = single(STATELESS, { store: { replicaLagMs: 1000 } });
    const s = login();
    assert.equal(call({ method: 'GET', path: '/cart', session: s }).body.from, 'replica');
    assert.equal(call({ method: 'GET', path: '/cart', session: s, cartVersion: 9999 }).body.from, 'primary');
  });

  it('a price change is saved, and seen here, even if nobody can be told', () => {
    const { call, store, inst } = single();
    call({ method: 'GET', path: '/products/sku-1' });
    store.subs.clear();
    store._publish = () => { throw new StoreUnavailable('s0'); };
    assert.equal(call({ method: 'PUT', path: '/products/sku-1', body: { price: 7 }, admin: true }).status, 200);
    assert.equal(call({ method: 'GET', path: '/products/sku-1' }).body.price, 7);
    assert.equal(inst.counts.publishFailed, 1);
  });

  it('a logout that did not reach every instance answers 503 and can be repeated', () => {
    const { call, login, store } = single(STATELESS_TOKENS);
    const t = login();
    const publish = store._publish;
    store._publish = () => { throw new StoreUnavailable('s0'); };
    assert.equal(call({ method: 'POST', path: '/logout', session: t }).status, 503);
    store._publish = publish;
    assert.equal(call({ method: 'POST', path: '/logout', session: t }).status, 200);
    assert.equal(call({ method: 'GET', path: '/whoami', session: t }).status, 401);
    assert.equal(store.view(newCtx()).get('deny:list').value.length, 1);
  });

  it('the price cache holds at most 10,000 prices', () => {
    const { call, inst } = single();
    for (let i = 0; i < 10_050; i++) call({ method: 'GET', path: `/products/sku-${i}`, ip: `c${i}` });
    assert.equal(inst.local.cache.size, 10_000);
    assert.equal(call({ method: 'GET', path: '/products/sku-10049' }).body.cached, true);
    assert.equal(call({ method: 'GET', path: '/products/sku-0' }).body.cached, false, 'the oldest went first');
  });

  it('stop() loses everything held in memory', () => {
    const { login, call, inst } = single(STATEFUL);
    const s = login();
    call({ method: 'POST', path: '/cart/items', body: { sku: 'sku-1' }, session: s });
    inst.connect('ann');
    assert.deepEqual(inst.stop(), { sessions: 1, carts: 1, files: 0, connections: 1 });
  });
});

describe('cron, fan-out and cache across a fleet', () => {
  it('cron: every instance runs it (every), one does (leader, once)', () => {
    for (const [jobs, want] of [['every', 4], ['leader', 1], ['once', 1]]) {
      const w = world({ ...STATELESS, jobs });
      w.cluster.cronTick(1);
      assert.equal(w.shared.sink.total, want, jobs);
    }
  });

  it('leader: the lease holder renews and keeps its token; another takes over after expiry', () => {
    const w = world({ ...STATELESS, jobs: 'leader' }, { instances: 2 });
    const [a, b] = w.cluster.alive().map((m) => m.inst);
    assert.deepEqual(a.cronCheck(1), { run: true, token: 1 });
    assert.equal(b.cronCheck(1).run, false);
    w.clock.run(w.clock.now() + 60_000);
    assert.deepEqual(a.cronCheck(2), { run: true, token: 1 });
    w.clock.run(w.clock.now() + w.shared.leaseMs + 1);
    assert.deepEqual(b.cronCheck(3), { run: true, token: 2 });
  });

  it('the reminder sink refuses a repeated tick and remembers a bounded number of them', () => {
    const w = world({ ...STATELESS, jobs: 'leader' });
    w.cluster.cronTick(1);
    w.cluster.cronTick(1);
    assert.equal(w.shared.sink.total, 1);
    const sink = new ReminderSink({ keepTicks: 3 });
    for (let t = 1; t <= 5; t++) assert.equal(sink.run('i-1', t, 1), true);
    assert.deepEqual([...sink.runs.keys()], [3, 4, 5]);
    assert.equal(sink.total, 5);
  });

  it('a graceful stop survives a store that is down: the lease then runs out by itself', () => {
    const w = world({ ...STATELESS, jobs: 'leader' }, { instances: 2 });
    w.cluster.cronTick(1);
    w.store.setDown(null, true);
    w.cluster.remove('i-1', 'close-first');
    w.store.setDown(null, false);
    assert.equal(w.cluster.alive().length, 1);
    assert.equal(w.cluster.alive()[0].inst.cronTick(2), false);
    w.clock.run(w.clock.now() + w.shared.leaseMs);
    assert.equal(w.cluster.alive()[0].inst.cronTick(3), true);
  });

  it('fan-out: local reaches only this instance\'s connections; pub/sub reaches all', () => {
    for (const [fanout, want] of [['local', 1], ['pubsub', 4]]) {
      const w = world({ ...STATELESS, fanout });
      const conns = w.cluster.alive().map((m) => m.inst.connect('ann'));
      const s = w.call({ method: 'POST', path: '/login', body: { user: 'ann' } }).session;
      w.call({ method: 'POST', path: '/cart/items', body: { sku: 'sku-1' }, session: s });
      assert.equal(conns.filter((c) => c.received.length === 1).length, want, fanout);
    }
  });
});
