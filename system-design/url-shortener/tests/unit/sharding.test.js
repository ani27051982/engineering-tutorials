/**
 * Unit tests for sharding: the consistent-hash ring, rebalancing,
 * replication lag and read policies, and hot-link replication.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { ManualClock } from '../../src/clock.js';
import { HashRing, HotKeyDetector, ShardedStore, movedWithModulo } from '../../src/sharding.js';
import { DuplicateKeyError, StoreUnavailableError } from '../../src/store.js';

const keys = Array.from({ length: 5000 }, (_, i) => `k${i.toString(36)}x`);

describe('HashRing', () => {
  it('spreads keys evenly with virtual nodes', () => {
    const ring = new HashRing({ nodes: ['a', 'b', 'c', 'd'], vnodes: 128 });
    const counts = {};
    for (const k of keys) counts[ring.owner(k)] = (counts[ring.owner(k)] ?? 0) + 1;
    for (const n of Object.values(counts)) assert.ok(n > 1000 && n < 1500, `uneven: ${JSON.stringify(counts)}`);
  });

  it('moves only about 1/(N+1) of the keys when a node is added, unlike modulo', () => {
    const ring = new HashRing({ nodes: ['a', 'b', 'c', 'd'], vnodes: 128 });
    const before = new Map(keys.map((k) => [k, ring.owner(k)]));
    ring.add('e');
    const moved = keys.filter((k) => ring.owner(k) !== before.get(k));
    assert.ok(moved.every((k) => ring.owner(k) === 'e'), 'keys only move to the new node');
    assert.ok(moved.length / keys.length < 0.3);
    assert.ok(movedWithModulo(keys, 4) / keys.length > 0.7);
  });

  it('lists distinct owners for replica placement', () => {
    const ring = new HashRing({ nodes: ['a', 'b', 'c'], vnodes: 16 });
    const owners = ring.owners('some-key', 3);
    assert.equal(new Set(owners).size, 3);
    assert.equal(owners[0], ring.owner('some-key'));
    assert.equal(ring.owners('x', 5).length, 3);
  });
});

describe('ShardedStore', () => {
  it('routes every key to one shard and rebalances when a shard is added', async () => {
    const store = new ShardedStore({ shards: 4, followers: 1, replication: 'sync' });
    for (const k of keys) await store.insert({ code: k, url: `https://e.com/${k}` });
    const { moved, total } = store.addShard('s4');
    assert.equal(total, keys.length);
    assert.ok(moved > 500 && moved < 1600);
    for (const k of keys) assert.equal((await store.get(k)).url, `https://e.com/${k}`, `${k} lost after rebalancing`);
    assert.equal(store.distribution().s4, moved);
  });

  it('conditional insert rejects an existing code, including a deleted one', async () => {
    const store = new ShardedStore({ shards: 2 });
    await store.insert({ code: 'abcd', url: 'https://a.com' });
    await assert.rejects(store.insert({ code: 'abcd', url: 'https://b.com' }), DuplicateKeyError);
    assert.equal(await store.delete('abcd'), true);
    await assert.rejects(store.insert({ code: 'abcd', url: 'https://evil.com' }), DuplicateKeyError);
    assert.equal(await store.delete('abcd'), false);
  });

  it('anomaly: reading a follower right after a write misses the new link (eventual consistency)', async () => {
    const store = new ShardedStore({ shards: 2, followers: 2, readPolicy: 'replica', replication: 'manual' });
    await store.insert({ code: 'fresh01', url: 'https://e.com' });
    assert.equal(store.lag(), 1);
    assert.equal(await store.get('fresh01'), null, 'stale read: the follower has not applied the write yet');
    store.replicate();
    assert.equal((await store.get('fresh01')).url, 'https://e.com');
  });

  it('replica-fallback: a follower miss is confirmed on the primary (read-your-writes)', async () => {
    const store = new ShardedStore({ shards: 2, followers: 2, replication: 'manual' });
    await store.insert({ code: 'fresh01', url: 'https://e.com' });
    assert.equal((await store.get('fresh01')).url, 'https://e.com');
    assert.equal(store.primaryFallbacks, 1);
    store.replicate();
    await store.get('fresh01');
    assert.equal(store.primaryFallbacks, 1, 'once replicated, the follower answers alone');
  });

  it('async replication catches up on the next event-loop turn', async () => {
    const store = new ShardedStore({ shards: 2, followers: 1, readPolicy: 'replica', replication: 'async' });
    await store.insert({ code: 'later01', url: 'https://e.com' });
    await new Promise((resolve) => setImmediate(resolve));
    assert.equal(store.lag(), 0);
    assert.ok(await store.get('later01'));
  });

  it('spreads a hot link over every node holding a copy', async () => {
    const clock = new ManualClock(0);
    const store = new ShardedStore({ shards: 8, followers: 2, replication: 'sync', hot: { threshold: 100, windowMs: 1000, fanout: 2 }, clock });
    await store.insert({ code: 'viral01', url: 'https://e.com/v' });
    for (let i = 0; i < 1000; i++) {
      clock.advance(0.5);
      assert.equal((await store.get('viral01')).url, 'https://e.com/v');
    }
    const reads = [...store.nodeReads.values()];
    assert.equal(reads.length, 9, '3 shards x 3 nodes');
    assert.ok(Math.max(...reads) < 250, `still concentrated: ${reads}`);
  });

  it('deleting a hot link removes its copies, so no node serves it any more', async () => {
    const clock = new ManualClock(0);
    const store = new ShardedStore({ shards: 4, followers: 1, replication: 'sync', hot: { threshold: 5, windowMs: 1000, fanout: 2 }, clock });
    await store.insert({ code: 'viral01', url: 'https://e.com/v' });
    for (let i = 0; i < 20; i++) await store.get('viral01');
    await store.delete('viral01');
    for (let i = 0; i < 10; i++) assert.equal((await store.get('viral01')).deleted, true);
  });

  it('drops the copies of links that are no longer hot, even if nobody reads them again', async () => {
    const clock = new ManualClock(0);
    const store = new ShardedStore({ shards: 4, followers: 1, replication: 'sync', hot: { threshold: 5, windowMs: 1000, fanout: 2 }, clock });
    const copies = () => [...store.sets.values()].reduce((n, s) => n + s.hotCopies.size, 0);
    for (let k = 0; k < 20; k++) {
      await store.insert({ code: `viral${k}`, url: 'https://e.com/v' });
      for (let i = 0; i < 5; i++) await store.get(`viral${k}`);
    }
    assert.equal(copies(), 40);
    clock.advance(10_000);
    await store.get('viral0'); // any read in a later window cleans up
    assert.equal(copies(), 0);
    assert.equal(store.hot.detector.hotUntil.size, 0);
  });

  it('no failover: with its follower down a link cannot be read, although other nodes have it', async () => {
    const store = new ShardedStore({ shards: 1, followers: 2, replication: 'sync' });
    await store.insert({ code: 'abcd', url: 'https://e.com' });
    await store.get('abcd');
    const [follower] = store.nodeReads.keys();
    store.hook = (node) => {
      if (node === follower) throw new StoreUnavailableError(`${node} down`);
    };
    for (let i = 0; i < 3; i++) await assert.rejects(store.get('abcd'), StoreUnavailableError);
  });

  it('a failing node surfaces as an error the service maps to 503', async () => {
    const store = new ShardedStore({ shards: 2, followers: 1, replication: 'sync' });
    await store.insert({ code: 'abcd', url: 'https://e.com' });
    store.hook = () => {
      throw new StoreUnavailableError('node down');
    };
    await assert.rejects(store.get('abcd'), StoreUnavailableError);
  });
});

describe('HotKeyDetector', () => {
  it('flags keys over the threshold and forgets them after a quiet window', () => {
    const clock = new ManualClock(0);
    const d = new HotKeyDetector({ threshold: 3, windowMs: 1000, clock });
    assert.deepEqual([d.observe('k'), d.observe('k'), d.observe('k')], [false, false, true]);
    clock.set(1500);
    assert.equal(d.observe('k'), true, 'stays hot through the next window');
    clock.set(3500);
    assert.equal(d.observe('k'), false);
  });
});
