/**
 * Deterministic scenarios behind the regression golden files. The generator
 * (generate-golden.js) writes their output to tests/regression/golden and
 * the regression tests run them again and compare, so both always share
 * one script. Everything is seeded: a fixed clock and a fixed PRNG.
 * @module scenarios
 *
 * @author Animesh Kumar Dubey
 */

import { ClickAnalytics } from '../src/analytics.js';
import * as base62 from '../src/base62.js';
import { estimate } from '../src/capacity.js';
import { ManualClock } from '../src/clock.js';
import { LRUCache } from '../src/lru.js';
import { UrlShortener } from '../src/service.js';
import { DEFAULT_EPOCH_MS, SnowflakeGenerator, decompose } from '../src/snowflake.js';
import { CachedStore, SlowStore } from '../src/store.js';
import { scaledAll } from './scaled-scenarios.js';

/**
 * mulberry32: a tiny seeded PRNG, so "random" traffic is identical on
 * every run and every machine.
 * @param {number} seed
 * @returns {() => number} uniform floats in [0, 1)
 */
export function mulberry32(seed) {
  let a = seed >>> 0;
  return () => {
    a = (a + 0x6d2b79f5) >>> 0;
    let t = a;
    t = Math.imul(t ^ (t >>> 15), t | 1);
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

/** base62 of interesting values, as [decimal string, code] pairs. */
export function base62Cases() {
  const values = [0n, 1n, 61n, 62n, 3843n, 3844n, 238328n, 56800235583n, 2n ** 53n, 2n ** 53n + 1n, 2n ** 63n - 1n, 2n ** 64n - 1n];
  return values.map((v) => [v.toString(), base62.encode(v)]);
}

/** Snowflake IDs from worker 5 over a scripted clock. */
export function snowflakeCases() {
  const clock = new ManualClock(DEFAULT_EPOCH_MS + 86_400_000); // one day after the epoch
  const gen = new SnowflakeGenerator({ workerId: 5, clock });
  const steps = [0, 0, 0, 1, 0, 999, 0, 86_400_000];
  return steps.map((advance) => {
    clock.advance(advance);
    const id = gen.next();
    return { id: id.toString(), code: base62.encode(id), ...decompose(id) };
  });
}

/** An LRU operation script and its results (null for mutators). */
export function lruScript() {
  const cache = new LRUCache(3);
  const ops = [['set', 'a', 1], ['set', 'b', 2], ['set', 'c', 3], ['get', 'a'], ['set', 'd', 4], ['get', 'b'], ['get', 'c'], ['set', 'a', 10], ['set', 'e', 5], ['keys'], ['get', 'd'], ['size']];
  const expected = ops.map(([op, ...args]) => {
    if (op === 'set') return cache.set(...args) ?? null;
    if (op === 'get') return cache.get(...args) ?? null;
    if (op === 'keys') return cache.keys();
    return cache.size;
  });
  return { capacity: 3, ops, expected, evictions: cache.evictions };
}

/**
 * Cache-aside under a skewed read trace: 2,000 reads over 200 links, the
 * link drawn as floor(200 * u^3) so low-numbered links are hot (a rough
 * power law), against caches of several sizes.
 */
export async function cacheAsideTrace() {
  const rows = [];
  for (const capacity of [10, 20, 50, 200]) {
    const db = new SlowStore();
    for (let i = 0; i < 200; i++) await db.insert({ code: `c${i}`, url: `https://example.com/${i}` });
    const store = new CachedStore(db, { capacity });
    const rand = mulberry32(2026);
    for (let i = 0; i < 2000; i++) await store.get(`c${Math.floor(200 * rand() ** 3)}`);
    const s = store.stats();
    rows.push({ capacity, hits: s.hits, misses: s.misses, dbReads: db.reads, evictions: s.evictions, hitRatioPct: Math.round(s.hitRatio * 1000) / 10 });
  }
  return rows;
}

/** End-to-end service flow without HTTP: create, click, read stats. */
export async function serviceFlow() {
  const clock = new ManualClock(Date.UTC(2026, 5, 30, 23, 58));
  const analytics = new ClickAnalytics({ clock });
  const app = new UrlShortener({
    store: new CachedStore(new SlowStore(), { capacity: 10 }),
    ids: new SnowflakeGenerator({ workerId: 9, clock }),
    analytics,
    clock,
    baseUrl: 'https://sho.rt',
  });
  const created = [];
  created.push(await app.shorten({ url: 'https://example.com/a' }));
  created.push(await app.shorten({ url: 'https://example.com/b', permanent: true }));
  created.push(await app.shorten({ url: 'https://example.com/c', alias: 'launch-day' }));
  const referrers = ['https://news.example/x', null, 'https://social.example/p/1', 'https://news.example/y'];
  const redirects = [];
  for (let i = 0; i < 8; i++) {
    clock.advance(30_000); // crosses midnight UTC part-way through
    const code = created[i % 3].code;
    redirects.push({ code, ...(await app.resolve(code, { referrer: referrers[i % referrers.length] })) });
  }
  const stats = [];
  for (const { code } of created) stats.push(await app.stats(code));
  return { created, redirects, stats, cache: app.store.stats() };
}

/** All golden files: name -> value (the scaled ones come from scaled-scenarios.js). */
export async function all() {
  return {
    base62: base62Cases(),
    snowflake: snowflakeCases(),
    lru: lruScript(),
    cache_aside: await cacheAsideTrace(),
    service_flow: await serviceFlow(),
    capacity: estimate(),
    ...(await scaledAll()),
  };
}
