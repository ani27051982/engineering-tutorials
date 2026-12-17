/**
 * Unit tests for the TTL read cache with a negative cache.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { ManualClock } from '../../src/clock.js';
import { TieredReadCache } from '../../src/readcache.js';
import { SlowStore } from '../../src/store.js';

async function setup(options = {}) {
  const clock = new ManualClock(Date.UTC(2026, 0, 1));
  const db = new SlowStore();
  await db.insert({ code: 'abcd', url: 'https://e.com/a' });
  return { clock, db, cache: new TieredReadCache(db, { clock, ttlMs: 60_000, negativeTtlMs: 5_000, ...options }) };
}

describe('TieredReadCache', () => {
  it('serves repeat reads from memory until the TTL expires', async () => {
    const { clock, db, cache } = await setup();
    for (let i = 0; i < 10; i++) await cache.get('abcd');
    assert.equal(db.reads, 1);
    clock.advance(60_001);
    await cache.get('abcd');
    assert.equal(db.reads, 2);
    assert.equal(cache.stats().expired, 1);
  });

  it('caches "not found" for a short time, so repeated probes cost one database read', async () => {
    const { clock, db, cache } = await setup();
    for (let i = 0; i < 100; i++) assert.equal(await cache.get('nope1234'), null);
    assert.equal(db.reads, 1);
    assert.equal(cache.stats().negativeHits, 99);
    clock.advance(5_001);
    await cache.get('nope1234');
    assert.equal(db.reads, 2);
  });

  it('keeps negative entries apart, so a scan cannot evict hot links', async () => {
    const { db, cache } = await setup({ capacity: 2, negativeCapacity: 2 });
    await cache.get('abcd');
    for (let i = 0; i < 1000; i++) await cache.get(`scan${i}`);
    const before = db.reads;
    await cache.get('abcd');
    assert.equal(db.reads, before, 'the hot link is still cached');
  });

  it('creating a link clears its negative entry on this instance', async () => {
    const { cache } = await setup();
    assert.equal(await cache.get('promo-1'), null);
    await cache.insert({ code: 'promo-1', url: 'https://e.com/p' });
    assert.equal((await cache.get('promo-1')).url, 'https://e.com/p');
  });

  it('never keeps a link in cache past its own expiry', async () => {
    const { clock, db, cache } = await setup();
    const expiresAt = new Date(clock.now() + 10_000).toISOString();
    await db.insert({ code: 'brief1', url: 'https://e.com/b', expiresAt });
    await cache.get('brief1');
    clock.advance(10_001);
    await cache.get('brief1');
    assert.equal(db.reads, 2, 'reloaded instead of served from a stale entry');
  });

  it('coalesces concurrent misses for one code into one database read (single flight)', async () => {
    const clock = new ManualClock(0);
    const db = new SlowStore({ latencyMs: 5 });
    await db.insert({ code: 'hot1', url: 'https://e.com/h' });
    const cache = new TieredReadCache(db, { clock });
    const results = await Promise.all(Array.from({ length: 50 }, () => cache.get('hot1')));
    assert.ok(results.every((r) => r.url === 'https://e.com/h'));
    assert.equal(db.reads, 1);
    assert.equal(cache.stats().coalesced, 49);
  });

  it('does not cache errors', async () => {
    const clock = new ManualClock(0);
    let fail = true;
    const store = { get: async () => { if (fail) throw new Error('timeout'); return { code: 'x', url: 'https://e.com' }; } };
    const cache = new TieredReadCache(store, { clock });
    await assert.rejects(cache.get('abcd'));
    fail = false;
    assert.equal((await cache.get('abcd')).url, 'https://e.com');
  });

  it('enabled: false passes every read through (the "no cache" baseline)', async () => {
    const { db, cache } = await setup({ enabled: false });
    for (let i = 0; i < 5; i++) await cache.get('abcd');
    assert.equal(db.reads, 5);
  });
});
