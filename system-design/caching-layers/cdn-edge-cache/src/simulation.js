/**
 * The load simulation behind `make load-test`: a discrete-event run on a
 * virtual clock that drives the real cache code (EdgeCache, Pop, the
 * shield tier, PurgeBus, Origin) through modelled network links. The same
 * request sequence (seed 7) is replayed for each configuration, so every
 * number is identical on every run and is checked against
 * tests/regression/golden/load_test.json.
 *
 * Workload: 1,500 requests/s for 30 s from 3 regions (45% North America,
 * 35% Europe, 20% Asia-Pacific) to 12 PoPs; Poisson arrivals; objects
 * picked by Zipf (articles s=1.0 over 2,000, images s=0.9 over 4,000), plus
 * the current app bundle and a live manifest with a 1 s TTL; 85% of
 * clients accept gzip; 10% of article links carry utm_* tracking
 * parameters in random order; from 5 s on, a breaking story that nobody
 * has cached takes 20% of all requests (a flash crowd). The origin has 48 workers, a queue of 400,
 * and takes 15 ms plus 1 ms per 20 KB per answer.
 * @module simulation
 *
 * @author Animesh Kumar Dubey
 */

import { buildCdn } from './cdn.js';
import { VirtualScheduler, mulberry32 } from './clock.js';
import { bodyBytes } from './edge.js';
import { PurgeBus, purgeDelays } from './invalidation.js';
import { percentile } from './metrics.js';
import { Origin } from './origin.js';

export const WORKLOAD = Object.freeze({
  durationSec: 30, ratePerSec: 1500, seed: 7, articles: 2000, images: 4000,
  articleZipf: 1.0, imageZipf: 0.9, mix: { article: 0.55, image: 0.28, static: 0.07, live: 0.10 },
  breaking: { atMs: 5000, share: 0.2, id: 1999 },
  gzipShare: 0.85, trackingShare: 0.10,
  origin: { workers: 48, queueLimit: 400, baseMs: 15, msPer20KB: 1 },
  serversPerPop: 4, edgeServerMB: 256, shieldMB: 4000,
});

export const CONFIGS = Object.freeze([
  { name: 'no shield', shield: 'none', collapsing: false },
  { name: 'shield', shield: 'regional', collapsing: false },
  { name: 'shield + collapsing', shield: 'regional', collapsing: true },
  { name: 'origin down 10-22 s, stale-if-error', shield: 'regional', collapsing: true, outage: [10000, 22000] },
  { name: 'origin down 10-22 s, no stale-if-error', shield: 'regional', collapsing: true, outage: [10000, 22000], honourSie: false },
  { name: 'edit top 20 at 15 s, no purge', shield: 'regional', collapsing: true, edit: { atMs: 15000, top: 20, purge: false } },
  { name: 'edit top 20 at 15 s, purge by tag', shield: 'regional', collapsing: true, edit: { atMs: 15000, top: 20, purge: true } },
]);

/** Inverse-CDF sampler of ranks 1..n with weight 1/k^s. */
export function zipf(n, s) {
  const cdf = new Float64Array(n);
  let total = 0;
  for (let k = 1; k <= n; k++) {
    total += 1 / k ** s;
    cdf[k - 1] = total;
  }
  return (u) => {
    const x = u * total;
    let lo = 0;
    let hi = n - 1;
    while (lo < hi) {
      const mid = (lo + hi) >> 1;
      if (cdf[mid] < x) lo = mid + 1;
      else hi = mid;
    }
    return lo + 1;
  };
}

/**
 * The request sequence, identical for every configuration.
 * @param {typeof WORKLOAD} w
 * @param {string[][]} popsByRegion
 * @param {string} release
 */
export function makeWorkload(w = WORKLOAD, regions, release) {
  const rand = mulberry32(w.seed);
  const article = zipf(w.articles, w.articleZipf);
  const image = zipf(w.images, w.imageZipf);
  const out = [];
  let t = 0;
  const end = w.durationSec * 1000;
  for (;;) {
    t += -Math.log(1 - rand()) * (1000 / w.ratePerSec);
    if (t >= end) break;
    let u = rand();
    let region = regions[regions.length - 1];
    for (const r of regions) {
      if (u < r.clientShare) {
        region = r;
        break;
      }
      u -= r.clientShare;
    }
    const pop = region.pops[Math.floor(rand() * region.pops.length)].id;
    const k = rand();
    const m = w.mix;
    let url;
    if (w.breaking && t >= w.breaking.atMs && rand() < w.breaking.share) {
      // Breaking news: a story nobody had cached is suddenly a fifth of all traffic.
      url = `/articles/${w.breaking.id}`;
    } else if (k < m.article) {
      url = `/articles/${article(rand())}`;
      if (rand() < w.trackingShare) url += rand() < 0.5 ? '?utm_source=newsletter&utm_medium=email' : '?utm_medium=email&utm_source=newsletter';
    } else if (k < m.article + m.image) url = `/images/${image(rand())}.jpg`;
    else if (k < m.article + m.image + m.static) url = `/static/app.${release}.js`;
    else url = '/live/manifest.m3u8';
    out.push({ at: t, pop, region: region.name, url, gzip: rand() < w.gzipShare });
  }
  return out;
}

const r1 = (x) => Math.round(x * 10) / 10;
const r2 = (x) => Math.round(x * 100) / 100;
const pct = (a, b) => (b === 0 ? 0 : r1((100 * a) / b));

/** Sums the counters of a list of nodes. */
function sum(nodes) {
  const out = {};
  for (const n of nodes) for (const [k, v] of Object.entries(n.stats)) out[k] = (out[k] ?? 0) + v;
  return out;
}

/** Share of requests answered without an upstream request of their own. */
function hitRatio(s) {
  return pct((s.hit ?? 0) + (s.stale ?? 0) + (s.collapsed ?? 0), s.requests ?? 0);
}

/**
 * Runs one configuration.
 * @param {object} config one of CONFIGS
 * @param {typeof WORKLOAD} [w]
 */
export async function runConfig(config, w = WORKLOAD) {
  const timers = new VirtualScheduler();
  const o = w.origin;
  const origin = new Origin({
    timers, materialise: false, workers: o.workers, queueLimit: o.queueLimit,
    catalog: { articles: w.articles, images: w.images },
    serviceMs: (desc, bytes) => o.baseMs + (o.msPer20KB * bytes) / 20_000,
  });
  // Count the origin requests for the breaking story (the flash crowd).
  const breakingPath = w.breaking ? `/articles/${w.breaking.id}` : null;
  let breakingAtOrigin = 0;
  const countingOrigin = {
    handle: (req) => {
      if (req.url.split('?')[0] === breakingPath) breakingAtOrigin++;
      return origin.handle(req);
    },
  };
  const cdn = buildCdn({
    timers, origin: countingOrigin, shield: config.shield, collapsing: config.collapsing, honourSie: config.honourSie ?? true,
    serversPerPop: w.serversPerPop, edgeServerBytes: w.edgeServerMB * 1e6, shieldBytes: w.shieldMB * 1e6,
  });
  const requests = makeWorkload(w, cdn.regions, origin.release);
  const latencies = new Float64Array(requests.length);
  let done = 0;
  let errors = 0;
  let bytesToClients = 0;
  let staleAfterEdit = 0;
  let staleAfterEditMaxMs = 0;
  let editedServed = 0;
  const edited = new Set();
  let editAt = Infinity;
  let purge = null;

  if (config.outage) {
    timers.setTimeout(() => (origin.down = '503'), config.outage[0]);
    timers.setTimeout(() => (origin.down = false), config.outage[1]);
  }
  if (config.edit) {
    timers.setTimeout(() => {
      editAt = timers.now();
      for (let id = 1; id <= config.edit.top; id++) {
        origin.bump(`/articles/${id}`);
        edited.add(`/articles/${id}`);
      }
      if (config.edit.purge) {
        const bus = new PurgeBus({ timers, delayMs: purgeDelays(cdn.regions) });
        const targets = { shields: [...cdn.shields.values()], pops: cdn.pops };
        Promise.all([...edited].map((p) => bus.purge(targets, { tag: `article-${p.split('/')[2]}` }))).then((all) => {
          purge = { issuedAtMs: editAt, completedAtMs: Math.max(...all.map((a) => a.completedAt)), objectsRemoved: all.reduce((t, a) => t + a.removed, 0) };
        });
      }
    }, config.edit.atMs);
  }

  requests.forEach((r, i) => {
    timers.setTimeout(() => {
      const start = timers.now();
      const headers = { 'accept-encoding': r.gzip ? 'gzip' : 'identity', 'x-request-id': `r${i}` };
      cdn.request(r.pop, { method: 'GET', host: 'news.example', url: r.url, headers, id: `r${i}` }).then((res) => {
        latencies[i] = timers.now() - start;
        done++;
        if (res.status >= 500) errors++;
        bytesToClients += bodyBytes(res.body);
        const path = r.url.split('?')[0];
        if (edited.has(path) && timers.now() >= editAt) {
          editedServed++;
          if (Number(res.headers['x-version']) < origin.version(path)) {
            staleAfterEdit++;
            staleAfterEditMaxMs = Math.max(staleAfterEditMaxMs, timers.now() - editAt);
          }
        }
      });
    }, r.at);
  });
  await timers.run();
  if (done !== requests.length) throw new Error(`simulation: ${requests.length - done} requests never finished`);

  const edges = cdn.pops.flatMap((p) => [...p.servers.values()]);
  const shields = [...cdn.shields.values()];
  const e = sum(edges);
  const s = sum(shields);
  const lat = Array.from(latencies);
  return {
    config: config.name,
    requests: requests.length,
    edgeHitPct: hitRatio(e),
    shieldHitPct: shields.length ? hitRatio(s) : null,
    originRequests: origin.stats.requests,
    originReqPerSec: r1(origin.stats.requests / w.durationSec),
    originPeakPerSec: origin.peakPerSecond(),
    offloadPct: pct(requests.length - origin.stats.requests, requests.length),
    p50Ms: r2(percentile(lat, 50)),
    p95Ms: r2(percentile(lat, 95)),
    p99Ms: r2(percentile(lat, 99)),
    errorPct: pct(errors, requests.length),
    staleServed: e.stale,
    staleIfError: e.staleIfError + (s.staleIfError ?? 0),
    collapsed: e.collapsed + (s.collapsed ?? 0),
    breakingStoryOriginRequests: breakingAtOrigin,
    bytesToClientsGB: r2(bytesToClients / 1e9),
    originBytesGB: r2(origin.stats.bytesOut / 1e9),
    bytesSavedPct: pct(bytesToClients - origin.stats.bytesOut, bytesToClients),
    editedServedAfterEdit: config.edit ? editedServed : null,
    staleAfterEdit: config.edit ? staleAfterEdit : null,
    staleAfterEditMaxMs: config.edit ? r1(staleAfterEditMaxMs) : null,
    purge,
    originPeakQueue: origin.stats.peakQueue,
    originOverloaded: origin.stats.overloaded,
    tiers: {
      edge: { requests: e.requests, hit: e.hit, stale: e.stale, collapsed: e.collapsed, revalidated: e.revalidated, miss: e.miss, pass: e.pass, error: e.error },
      shield: shields.length ? { requests: s.requests, hit: s.hit, stale: s.stale, collapsed: s.collapsed, revalidated: s.revalidated, miss: s.miss, pass: s.pass, error: s.error } : null,
      origin: { requests: origin.stats.requests, ok: origin.stats.ok, notModified: origin.stats.notModified, unavailable: origin.stats.unavailable },
    },
  };
}

/** Every configuration, plus the workload description. */
export async function runAll(w = WORKLOAD, configs = CONFIGS) {
  const results = [];
  for (const c of configs) results.push(await runConfig(c, w));
  return { workload: w, results };
}
