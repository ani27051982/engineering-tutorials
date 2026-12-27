/**
 * Deterministic load simulation on a virtual clock (used by `make load-test`
 * and pinned by tests/regression/golden/load_test.json).
 *
 * It drives the REAL service code (UrlShortener.resolve, TieredReadCache,
 * ShardedStore with hot-link replication, RateLimiter, ClickProducer) with
 * a modelled workload, and models only what this process cannot have: the
 * time each database node takes. Every node is a FIFO queue with an
 * exponential service time; a read that would wait longer than the
 * timeout is rejected at once (load shedding) and becomes a 503. The queue
 * and the shedding belong to this model: the running server only maps a
 * StoreUnavailableError to 503.
 *
 * There is one app server: one cache and one set of token buckets see all
 * the traffic. With N servers the per-IP limit counts each part on its own.
 *
 * Workload: Zipf-distributed redirects over existing links (a few links
 * get most clicks), plus a scan attack: bots from a fixed set of IPs ask
 * for codes that do not exist, half replayed from a wordlist (so repeats
 * happen) and half freshly random.
 * @module simulation
 *
 * @author Animesh Kumar Dubey
 */

import { RateLimiter } from './abuse.js';
import { ClickAnalytics } from './analytics.js';
import { ClickBroker, ClickProducer } from './clicks.js';
import { ManualClock } from './clock.js';
import { Registry } from './metrics.js';
import { TieredReadCache } from './readcache.js';
import { HttpError, UrlShortener } from './service.js';
import { ShardedStore } from './sharding.js';
import { StoreUnavailableError } from './store.js';
import * as base62 from './base62.js';

/**
 * mulberry32: a tiny seeded PRNG, so "random" traffic is identical on every run.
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

/**
 * Samples ranks 0..n-1 with P(rank k) proportional to 1 / (k+1)^s.
 * @param {number} n @param {number} s @param {() => number} rand
 * @returns {() => number}
 */
export function zipfSampler(n, s, rand) {
  const cdf = new Float64Array(n);
  let total = 0;
  for (let k = 0; k < n; k++) {
    total += 1 / (k + 1) ** s;
    cdf[k] = total;
  }
  return () => {
    const u = rand() * total;
    let lo = 0;
    let hi = n - 1;
    while (lo < hi) {
      const mid = (lo + hi) >>> 1;
      if (cdf[mid] < u) lo = mid + 1;
      else hi = mid;
    }
    return lo;
  };
}

/** The modelled deployment and traffic. */
export const WORKLOAD = Object.freeze({
  links: 100_000,
  zipfS: 1.0,
  legitQps: 20_000,
  scanQps: 5_000,
  botIps: 100,
  wordlist: 2_000,
  durationSec: 6,
  seed: 2026,
  shards: 8,
  followers: 2,
  dbServiceMs: 1.0, // mean, exponential: 1,000 reads/s per node, 24 nodes
  dbNetworkMs: 0.5,
  dbTimeoutMs: 50,
  appMs: 0.3,
  cacheCapacity: 10_000,
  ttlMs: 300_000,
  negativeTtlMs: 10_000,
  redirectLimit: { ratePerSec: 20, burst: 40 },
});

/** The configurations compared. */
export const CONFIGS = Object.freeze([
  { name: 'no cache', cache: false, negative: false, rateLimit: false },
  { name: 'cache', cache: true, negative: false, rateLimit: false },
  { name: 'cache + negative cache', cache: true, negative: true, rateLimit: false },
  { name: 'cache + negative + IP limit', cache: true, negative: true, rateLimit: true },
]);

/**
 * Codes of the existing links: n distinct random 7-character codes (what
 * FeistelCodec produces looks the same, but costs 5 HMACs per code).
 */
function existingCodes(n, rand) {
  const set = new Set();
  while (set.size < n) set.add(randomCode(rand));
  return [...set];
}

function randomCode(rand) {
  let s = '';
  for (let i = 0; i < 7; i++) s += base62.ALPHABET[Math.floor(rand() * 62)];
  return s;
}

const r2 = (x) => Math.round(x * 100) / 100;
const r1 = (x) => Math.round(x * 10) / 10;

/**
 * Runs one configuration.
 * @param {{name: string, cache: boolean, negative: boolean, rateLimit: boolean}} config
 * @param {object} [workload]
 * @returns {Promise<object>} the row for the results table
 */
export async function simulate(config, workload = WORKLOAD) {
  const w = workload;
  const rand = mulberry32(w.seed); // same traffic for every config
  const serviceRand = mulberry32(w.seed + 1);
  const clock = new ManualClock(Date.UTC(2026, 6, 1));
  const t0 = clock.now();

  // Database model: one FIFO queue per node.
  const nodes = new Map();
  let ctx = null;
  const hook = (nodeId, op) => {
    if (op !== 'read') return;
    let n = nodes.get(nodeId);
    if (!n) nodes.set(nodeId, (n = { freeAt: 0, reads: 0 }));
    const now = clock.now() + ctx.dbMs; // a fallback read starts after the first one returns
    const start = Math.max(now, n.freeAt);
    if (start - now > w.dbTimeoutMs) {
      ctx.dbMs += w.dbNetworkMs;
      throw new StoreUnavailableError(`${nodeId} overloaded`);
    }
    const service = -Math.log(1 - serviceRand()) * w.dbServiceMs;
    n.freeAt = start + service;
    n.reads++;
    ctx.dbMs += w.dbNetworkMs + (start - now) + service;
  };
  const db = new ShardedStore({ shards: w.shards, followers: w.followers, replication: 'manual', hot: { threshold: 200, windowMs: 1000, fanout: 2 }, clock });
  const codes = existingCodes(w.links, rand);
  const createdAt = new Date(t0).toISOString();
  for (const code of codes) await db.insert({ code, url: `https://example.com/${code}`, permanent: false, createdAt });
  db.replicate();
  db.hook = hook;

  const store = new TieredReadCache(db, { clock, enabled: config.cache, negative: config.negative, capacity: w.cacheCapacity, negativeCapacity: w.cacheCapacity, ttlMs: w.ttlMs, negativeTtlMs: w.negativeTtlMs });
  const limits = config.rateLimit ? { redirect: new RateLimiter({ ...w.redirectLimit, clock }) } : {};
  const producer = new ClickProducer({ broker: new ClickBroker(), clock, batchSize: 1000 });
  const app = new UrlShortener({ store, analytics: new ClickAnalytics({ clock }), clicks: producer, clock, limits, metrics: new Registry(), codes: { next: () => 'unused' } });

  // Traffic.
  const order = Array.from({ length: w.links }, (_, i) => i);
  for (let i = order.length - 1; i > 0; i--) {
    const j = Math.floor(rand() * (i + 1));
    [order[i], order[j]] = [order[j], order[i]]; // popularity unrelated to creation order
  }
  const zipf = zipfSampler(w.links, w.zipfS, rand);
  const known = new Set(codes);
  const wordlist = [];
  while (wordlist.length < w.wordlist) {
    const c = randomCode(rand);
    if (!known.has(c)) wordlist.push(c);
  }
  const totalQps = w.legitQps + w.scanQps;
  const endMs = t0 + w.durationSec * 1000;

  const latency = new Registry().histogram('sim_latency_ms', 'simulated latency', { buckets: [1], maxSamples: 1e7 });
  const counts = { requests: 0, legit: 0, scan: 0, 302: 0, 404: 0, 429: 0, 503: 0 };
  let t = t0;
  for (;;) {
    t += (-Math.log(1 - rand()) * 1000) / totalQps;
    if (t >= endMs) break;
    clock.set(t);
    const isScan = rand() < w.scanQps / totalQps;
    let code;
    let ip;
    if (isScan) {
      code = rand() < 0.5 ? wordlist[Math.floor(rand() * wordlist.length)] : randomCode(rand);
      ip = `bot-${Math.floor(rand() * w.botIps)}`;
      counts.scan++;
    } else {
      code = codes[order[zipf()]];
      ip = `user-${Math.floor(rand() * 1e6)}`;
      counts.legit++;
    }
    counts.requests++;
    ctx = { dbMs: 0 };
    let status;
    try {
      status = (await app.resolve(code, { ip })).status;
    } catch (err) {
      if (err instanceof HttpError) status = err.status;
      else if (err instanceof StoreUnavailableError) status = 503;
      else throw err;
    }
    counts[status] = (counts[status] ?? 0) + 1;
    // Redirects only: a rejected request is back within a millisecond or two
    // and would make an overloaded configuration look faster.
    if (!isScan && status === 302) latency.observe({}, w.appMs + ctx.dbMs);
  }

  const s = store.stats();
  const dbReads = [...nodes.values()].reduce((a, n) => a + n.reads, 0);
  const maxNode = Math.max(0, ...[...nodes.values()].map((n) => n.reads));
  const lat = latency.summary();
  return {
    config: config.name,
    requests: counts.requests,
    legit: counts.legit,
    scan: counts.scan,
    redirects: counts[302],
    notFound: counts[404],
    rateLimited: counts[429],
    errors: counts[503],
    errorRatePct: r2((100 * counts[503]) / counts.requests),
    throughputRps: Math.round((counts.requests - counts[503]) / w.durationSec),
    dbReadsPerSec: Math.round(dbReads / w.durationSec),
    maxNodeReadsPerSec: Math.round(maxNode / w.durationSec),
    hitRatioPct: r1(100 * s.hitRatio),
    p50Ms: r2(lat.p50),
    p95Ms: r2(lat.p95),
    p99Ms: r2(lat.p99),
  };
}

/** Runs every configuration. @returns {Promise<{workload: object, results: object[]}>} */
export async function runAll(workload = WORKLOAD) {
  const results = [];
  for (const c of CONFIGS) results.push(await simulate(c, workload));
  return { workload: { ...workload }, results };
}
