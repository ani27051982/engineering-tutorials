/**
 * The simulated session store: TTLs, atomic updates, versions, replicas
 * with lag, read-your-writes fallback, crash and failover, rebalancing,
 * hot keys, outages, pipelines, pub/sub, and the object store.
 *
 * Author: Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { mulberry32, SimClock } from '../../src/clock.js';
import { KVStore, latencyModel, MAX_TRACKED_KEYS, newCtx, ObjectStore, StoreUnavailable } from '../../src/store.js';

const make = (o = {}) => {
  const clock = new SimClock(1000);
  const store = new KVStore({ clock, ...o });
  const ctx = newCtx();
  return { clock, store, ctx, db: store.view(ctx) };
};

describe('KVStore basics', () => {
  it('set / get / del, one round trip each', () => {
    const { db, ctx } = make();
    db.set('k', { a: 1 });
    assert.deepEqual(db.get('k').value, { a: 1 });
    assert.equal(db.del('k'), true);
    assert.equal(db.get('k'), null);
    assert.equal(ctx.hops, 4);
  });

  it('keys expire after their TTL', () => {
    const { db, clock } = make();
    db.set('s', 1, { ttlMs: 100 });
    clock.run(1099);
    assert.ok(db.get('s'));
    clock.run(1100);
    assert.equal(db.get('s'), null);
  });

  it('setNX only sets a missing key; incr keeps the first TTL', () => {
    const { db, clock } = make();
    assert.equal(db.setNX('lease', 'a', { ttlMs: 50 }), true);
    assert.equal(db.setNX('lease', 'b', { ttlMs: 50 }), false);
    clock.run(1050);
    assert.equal(db.setNX('lease', 'b', { ttlMs: 50 }), true);
    assert.equal(db.incr('n', 1, { ttlMs: 100 }), 1);
    clock.run(1120);
    assert.equal(db.incr('n', 1, { ttlMs: 100 }), 2);
    clock.run(1151);
    assert.equal(db.incr('n', 1, { ttlMs: 100 }), 1);
  });

  it('update is atomic and every write gets a higher version', () => {
    const { db } = make();
    const v1 = db.update('cart:ann', (cur) => [...(cur ?? []), 'sku-1']);
    const v2 = db.update('cart:ann', (cur) => [...(cur ?? []), 'sku-2']);
    assert.ok(v2 > v1);
    assert.deepEqual(db.get('cart:ann').value, ['sku-1', 'sku-2']);
  });

  it('update deletes the key when the function returns undefined', () => {
    const { db, clock } = make({ replicaLagMs: 5 });
    const v1 = db.set('cart:ann', ['sku-1']);
    const v2 = db.update('cart:ann', () => undefined);
    assert.ok(v2 > v1, 'a delete is a write with a version');
    assert.equal(db.get('cart:ann'), null);
    assert.equal(db.update('cart:ann', () => undefined), v2, 'nothing to delete, nothing written');
    clock.run(1005);
    assert.equal(db.get('cart:ann', { replica: true, minVersion: v2 }), null);
  });

  it('batch() costs one round trip however many commands it holds', () => {
    const { db, ctx } = make({ latency: () => 1 });
    db.batch(() => {
      db.incr('a');
      db.incr('b');
      db.get('a');
    });
    assert.equal(ctx.hops, 1);
    assert.equal(ctx.storeMs, 1);
  });
});

describe('replicas', () => {
  it('a replica read can be stale; with minVersion it falls back to the primary', () => {
    const { db, clock, ctx } = make({ replicaLagMs: 20 });
    const v = db.set('cart:bo', ['sku-1']);
    assert.equal(db.get('cart:bo', { replica: true }), null);
    const ryw = db.get('cart:bo', { replica: true, minVersion: v });
    assert.equal(ryw.from, 'primary');
    assert.equal(ctx.staleFallbacks, 1);
    clock.run(1020);
    assert.equal(db.get('cart:bo', { replica: true, minVersion: v }).from, 'replica');
  });

  it('replication stays in order within a shard even when lag varies per write', () => {
    const lags = [50, 1];
    const { db, clock, store } = make({ replicaLagMs: () => lags.shift() ?? 1, shards: 1 }); // order is per shard
    db.set('a', 1);
    db.set('b', 2);
    clock.run(1010);
    assert.equal(db.get('b', { replica: true }), null, 'b must wait for a');
    clock.run(1050);
    assert.ok(db.get('b', { replica: true }));
    assert.equal(store.shards.get(store.shardOf('a')).appliedLsn >= 1, true);
  });

  it('crash loses the writes the replica had not received; failover promotes the replica', () => {
    const { db, clock, store } = make({ replicaLagMs: 100, shards: 1 });
    db.set('old', 1);
    clock.run(1200);
    db.set('new', 2);
    assert.equal(store.crash(null), 1);
    assert.throws(() => db.get('old'), StoreUnavailable);
    const r = store.failover('s0');
    assert.equal(r.lostWrites, 0, 'already counted by crash');
    assert.ok(db.get('old'));
    assert.equal(db.get('new'), null);
    const v = db.set('after', 3);
    assert.ok(v > 2, 'versions keep growing after a failover');
  });
});

describe('operations on the store', () => {
  it('a down shard throws StoreUnavailable and costs the timeout', () => {
    const { db, ctx, store } = make({ timeoutMs: 50 });
    store.setDown(null, true);
    assert.throws(() => db.get('x'), StoreUnavailable);
    assert.equal(ctx.storeMs, 50);
    store.setDown(null, false);
    assert.equal(db.get('x'), null);
  });

  it('addShard copies moved keys (ring: about a fifth move), without copy they are lost', () => {
    for (const copy of [true, false]) {
      const { db, store } = make();
      for (let i = 0; i < 2000; i++) db.set(`sess:${i}`, i, { ttlMs: 60_000 });
      const r = store.addShard('s4', { copy });
      assert.ok(r.movedPct > 10 && r.movedPct < 30, `${r.movedPct}`);
      let found = 0;
      for (let i = 0; i < 2000; i++) if (db.get(`sess:${i}`)) found++;
      assert.equal(found, copy ? 2000 : 2000 - r.moved);
    }
  });

  it('hotKeys ranks keys by operations', () => {
    const { db, store } = make();
    for (let i = 0; i < 30; i++) db.get('config:shop');
    for (let i = 0; i < 10; i++) db.get(`sess:${i}`);
    const [top] = store.hotKeys(1);
    assert.equal(top.key, 'config:shop');
    assert.equal(top.sharePct, 75);
  });

  it('an expired key that is read once more is freed on the replica too', () => {
    const { store, db, clock } = make({ shards: 1, replicaLagMs: 1 });
    for (let i = 0; i < 100; i++) db.set(`sess:${i}`, { user: `u${i}` }, { ttlMs: 100 });
    clock.run(clock.now() + 50);
    assert.equal(db.get('sess:7', { replica: true }).value.user, 'u7'); // the replica has them all
    clock.run(clock.now() + 100);
    for (let i = 0; i < 100; i++) assert.equal(db.get(`sess:${i}`), null);
    const [s] = store.shards.values();
    assert.deepEqual([s.data.size, s.replica.size], [0, 0]);
  });

  it('the per-key counters stay bounded and keep the hot keys', () => {
    const { store } = make();
    for (let i = 0; i < 1000; i++) store._count('config:shop');
    for (let i = 0; i < 2.5 * MAX_TRACKED_KEYS; i++) store._count(`rl:${i}`);
    assert.ok(store.keyOps.size <= MAX_TRACKED_KEYS);
    assert.equal(store.hotKeys(1)[0].ops, 1000);
  });

  it('pub/sub delivers to every subscriber, after the configured delay', () => {
    const { db, store, clock } = make({ pubsubDelayMs: 5 });
    const got = [];
    const off = store.subscribe('ch', (m) => got.push(m));
    store.subscribe('ch', (m) => got.push(m * 10));
    db.publish('ch', 1);
    assert.deepEqual(got, []);
    clock.run(1005);
    assert.deepEqual(got, [1, 10]);
    off();
    db.publish('ch', 2);
    clock.run(1010);
    assert.deepEqual(got, [1, 10, 20]);
  });

  it('latencyModel is seeded: same seed, same draws, never below the base', () => {
    const a = latencyModel({ baseMs: 0.25 }, mulberry32(3));
    const b = latencyModel({ baseMs: 0.25 }, mulberry32(3));
    for (let i = 0; i < 100; i++) {
      const x = a();
      assert.equal(x, b());
      assert.ok(x >= 0.25);
    }
  });

  it('ObjectStore: every reader sees every object, hops counted', () => {
    const o = new ObjectStore({ latency: () => 20 });
    const ctx = newCtx();
    o.put(ctx, 'uploads/x', { a: 1 });
    assert.deepEqual(o.get(ctx, 'uploads/x'), { a: 1 });
    assert.equal(o.get(ctx, 'uploads/y'), null);
    assert.equal(ctx.objectHops, 3);
    assert.equal(ctx.objectMs, 60);
  });
});
