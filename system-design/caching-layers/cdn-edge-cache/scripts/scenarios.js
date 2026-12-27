/**
 * The worked examples. Each returns plain JSON that is written to
 * tests/regression/golden/<name>.json by `make golden`, compared by the
 * regression tests, printed by `make run-all`, and drawn in docs/*.png.
 * Everything runs on a virtual clock with seeded randomness.
 *
 *   1. http_semantics  Cache-Control per object, Vary, the life of one cached article
 *   2. cache_keys      URL normalisation, its effect on the hit ratio, the byte LRU
 *   3. tiers           a flash crowd on 12 PoPs: shield and request collapsing; ages across tiers
 *   4. invalidation    purge by URL and tag, propagation and stale reads, purge order, versioned URLs
 *   5. edge_compute    geo redirect, A/B split, signed URLs, the cache-poisoning trap
 *   6. scaling         consistent hashing inside a PoP, hot keys, a server crash
 *   7. capacity        the back-of-the-envelope plan at 1x, 10x and 100x
 *
 * @author Animesh Kumar Dubey
 */

import { normaliseAcceptEncoding, normaliseUrl } from '../src/cache-key.js';
import { capacityPlan } from '../src/capacity.js';
import { REGIONS, buildCdn, link } from '../src/cdn.js';
import { VirtualScheduler, mulberry32 } from '../src/clock.js';
import { abBucket, createEdgeFunctions, localeFor, signUrl } from '../src/edge-compute.js';
import { EdgeCache, FORWARDED_HEADERS, bodyBytes } from '../src/edge.js';
import { parseCacheControl, storability, freshnessLifetime } from '../src/http-cache.js';
import { PurgeBus, purgeDelays } from '../src/invalidation.js';
import { ByteLru } from '../src/lru.js';
import { percentile } from '../src/metrics.js';
import { Origin, describePath } from '../src/origin.js';
import { HashRing, Pop } from '../src/pop.js';
import { zipf } from '../src/simulation.js';

const HOST = 'news.example';
const r1 = (x) => Math.round(x * 10) / 10;
const get = (url, headers = {}) => ({ method: 'GET', host: HOST, url, headers: { 'accept-encoding': 'gzip', ...headers } });

/** One edge node straight in front of the origin, with a link of `rttMs`. */
function single({ rttMs = 0, materialise = false, ...edge } = {}) {
  const timers = new VirtualScheduler();
  const origin = new Origin({ timers, materialise, authToken: 'cdn-secret' });
  const node = new EdgeCache({ name: 'edge-1', timers, upstream: link(timers, (r) => origin.handle(r), rttMs), upstreamHeaders: { 'x-cdn-auth': 'cdn-secret' }, ...edge });
  return { timers, origin, node, at: async (ms, req) => {
    if (ms > timers.now()) await timers.run(ms);
    return timers.settle(() => node.handle(req));
  } };
}

// ---------------------------------------------------------------------------
// 1. HTTP semantics
// ---------------------------------------------------------------------------
export async function httpSemanticsScenario() {
  // a) What a shared cache may do with each kind of answer.
  const timers = new VirtualScheduler();
  const origin = new Origin({ timers, materialise: false, authToken: 'cdn-secret' });
  const paths = ['/articles/7', '/images/7.jpg', '/static/app.r1a2b3.js', '/static/app.js', '/live/manifest.m3u8', '/en/', '/landing', '/private/report-7.pdf', '/api/me', '/nope'];
  const policies = [];
  for (const path of paths) {
    const req = get(path, { 'x-user': 'ana', 'x-cdn-auth': 'cdn-secret' });
    const res = await timers.settle(() => origin.handle(req));
    const cc = parseCacheControl(res.headers['cache-control']);
    const s = storability(req, res);
    policies.push({ path, status: res.status, cacheControl: res.headers['cache-control'], storable: s.ok, reason: s.reason, edgeTtlSec: s.ok ? freshnessLifetime(cc, res.headers) : 0, browserTtlSec: typeof cc['max-age'] === 'number' ? cc['max-age'] : 0, swrSec: cc['stale-while-revalidate'] ?? 0, sieSec: cc['stale-if-error'] ?? 0, vary: res.headers.vary ?? '', tags: res.headers['surrogate-key'] ?? '' });
  }
  const odd = [
    ['private, max-age=60', {}], ['no-store', {}], ['public, max-age=60', { 'set-cookie': 'sid=1' }],
    ['no-cache', { etag: '"a"' }], ['public, max-age=60', { vary: '*' }], ['max-age=60', {}, { authorization: 'Bearer x' }],
  ].map(([cc, extra, reqExtra = {}]) => {
    const s = storability({ method: 'GET', headers: reqExtra }, { status: 200, headers: { 'cache-control': cc, ...extra } });
    return { cacheControl: cc, extra: { ...extra, ...reqExtra }, storable: s.ok, reason: s.reason };
  });

  // b) Vary: Accept-Encoding with normalisation.
  const v = single();
  const vary = [];
  for (const ae of ['gzip', 'gzip, deflate, br', 'br', 'identity', 'gzip;q=0, identity', '*']) {
    const res = await v.at(0, get('/articles/7', { 'accept-encoding': ae }));
    vary.push({ acceptEncoding: ae, normalised: normaliseAcceptEncoding(ae), cache: res.cache, bytes: bodyBytes(res.body), encoding: res.headers['content-encoding'] ?? 'identity' });
  }

  // c) The life of one cached article at one edge (origin 40 ms away).
  const w = single({ rttMs: 40 });
  const life = [];
  const step = async (atSec, note, before) => {
    if (before) {
      await w.timers.run(atSec * 1000);
      before();
    }
    const start = atSec * 1000;
    await w.timers.run(start);
    let doneAt = 0;
    const res = await w.timers.settle(() => w.node.handle(get('/articles/7')).then((r) => {
      doneAt = w.timers.now(); // the client has its answer; a background refresh may still run
      return r;
    }));
    life.push({ atSec, note, cache: res.cache, status: res.status, age: res.headers.age === undefined ? null : Number(res.headers.age), version: res.headers['x-version'] ? Number(res.headers['x-version']) : null, ms: r1(doneAt - start), originRequests: w.origin.stats.requests, origin304: w.origin.stats.notModified });
  };
  await step(0, 'first request: miss, fetched from the origin');
  await step(4, 'fresh for 10 s (s-maxage): hit');
  await step(12, 'stale for 2 s, inside stale-while-revalidate=5: served at once, refreshed in the background (304)');
  await step(13, 'the background refresh made it fresh again');
  await step(20, 'the newsroom edits the article (version 2) but the copy is still fresh: a stale read', () => w.origin.bump('/articles/7'));
  await step(29, 'stale for 6 s, past stale-while-revalidate: the client waits for the refetch (new version)');
  await step(45, 'origin down, copy stale for 6 s: stale-if-error=300 serves it', () => (w.origin.down = '503'));
  await step(46, 'still down: served stale without asking the origin again (error backoff)');
  await step(400, 'down for 6 minutes, copy stale for about 360 s, past stale-if-error=300: error');
  await step(401, 'origin back', () => (w.origin.down = false));

  // d) Client revalidation: the browser already has the ETag.
  const c = single();
  const full = await c.at(0, get('/images/7.jpg'));
  const again = await c.at(1000, get('/images/7.jpg', { 'if-none-match': full.headers.etag }));
  const clientRevalidation = { firstStatus: full.status, firstBytes: bodyBytes(full.body), etag: full.headers.etag, secondStatus: again.status, secondBytes: bodyBytes(again.body), originRequests: c.origin.stats.requests };

  return { policies, odd, vary, life, clientRevalidation };
}

// ---------------------------------------------------------------------------
// 2. Cache keys and the byte LRU
// ---------------------------------------------------------------------------
export async function cacheKeysScenario() {
  const examples = [
    ['news.example', '/articles/7?b=2&a=1'], ['News.Example:80', '/articles/7?a=1&b=2'],
    ['news.example', '/articles/7?utm_source=x&a=1&b=2&fbclid=abc'], ['news.example', '/articles/7?a=1&b=2#comments'],
    ['news.example', '/%7Eeditor/notes'], ['news.example', '/~editor/notes'],
    ['news.example', '/a%2fb'], ['news.example', '/a/b'],
    ['news.example', '/static/app.js?v=2'], ['news.example', '/static/app.js?v=3'],
    ['news.example', '/private/report-7.pdf?expires=1800000000&sig=AbC'],
  ].map(([host, target]) => ({ host, target, key: normaliseUrl(host, target).key }));

  // Hit ratio with and without normalisation: 3,000 requests, 60 articles,
  // links shared with tracking parameters and random parameter order.
  const rand = mulberry32(3);
  const pick = zipf(60, 1.0);
  const reqs = [];
  for (let i = 0; i < 3000; i++) {
    const id = pick(rand());
    const params = [['page', '1'], ['lang', 'en']];
    if (rand() < 0.4) params.push(['utm_source', ['mail', 'social', 'push'][Math.floor(rand() * 3)]]);
    if (rand() < 0.2) params.push(['fbclid', `x${Math.floor(rand() * 1000)}`]);
    if (rand() < 0.5) params.reverse();
    reqs.push(`/articles/${id}?${params.map(([k, val]) => `${k}=${val}`).join('&')}`);
  }
  const hitRatio = [];
  for (const [label, opts] of [['raw URL as key', { ignoredParams: [], pathRules: [], sortQuery: false }], ['normalised key', {}]]) {
    const keys = new Set(reqs.map((u) => normaliseUrl(HOST, u, opts).key));
    const w = single();
    w.node.keyOf = (req) => normaliseUrl(req.host, req.url, opts).key;
    let hits = 0;
    for (const u of reqs) if ((await w.at(0, get(u))).cache === 'hit') hits++;
    hitRatio.push({ key: label, distinctKeys: keys.size, hits, hitPct: r1((100 * hits) / reqs.length), originRequests: w.origin.stats.requests });
  }

  // The byte LRU: 1 MB, objects up to 256 KB.
  const lru = new ByteLru({ maxBytes: 1_000_000, maxObjectBytes: 256_000 });
  for (let i = 0; i < 400; i++) lru.set(`thumb-${i}`, {}, 2_000);
  const afterThumbs = { objects: lru.size, bytes: lru.bytes, evictions: lru.evictions };
  lru.get('thumb-0'); // a hot thumbnail is touched
  lru.set('hero.jpg', {}, 250_000);
  const afterHero = { objects: lru.size, bytes: lru.bytes, evictions: lru.evictions, thumb0Kept: lru.has('thumb-0'), thumb1Kept: lru.has('thumb-1') };
  const videoStored = lru.set('video.mp4', {}, 40_000_000);
  const afterVideo = { stored: videoStored, objects: lru.size, bytes: lru.bytes, refused: lru.refused };
  // The bug it avoids: an LRU that counts entries holds 400 entries whatever their size.
  const entryCountLimit = { entries: 400, bytesIfAllAreHeroImages: 400 * 250_000 };
  return { examples, requests: reqs.length, hitRatio, lru: { maxBytes: 1_000_000, maxObjectBytes: 256_000, afterThumbs, afterHero, afterVideo, entryCountLimit } };
}

// ---------------------------------------------------------------------------
// 3. Tiers: shield and collapsing under a flash crowd
// ---------------------------------------------------------------------------
export async function tiersScenario() {
  const configs = [
    { name: 'no shield, no collapsing', shield: 'none', collapsing: false },
    { name: 'collapsing only', shield: 'none', collapsing: true },
    { name: 'regional shields, no collapsing', shield: 'regional', collapsing: false },
    { name: 'regional shields + collapsing', shield: 'regional', collapsing: true },
    { name: 'one origin shield + collapsing', shield: 'single', collapsing: true },
  ];
  const burst = [];
  for (const c of configs) {
    const timers = new VirtualScheduler();
    const origin = new Origin({ timers, materialise: false, serviceMs: () => 20 });
    const cdn = buildCdn({ timers, origin, shield: c.shield, collapsing: c.collapsing });
    const lat = [];
    // 50 readers per PoP within the first 50 ms, all for a story nobody has cached.
    const rand = mulberry32(5);
    for (const pop of cdn.pops) {
      for (let i = 0; i < 50; i++) {
        timers.setTimeout(() => {
          const t0 = timers.now();
          cdn.request(pop.id, get('/articles/1999')).then(() => lat.push(timers.now() - t0));
        }, rand() * 50);
      }
    }
    await timers.run();
    const edge = { hit: 0, collapsed: 0, miss: 0 };
    for (const n of cdn.pops.flatMap((p) => [...p.servers.values()])) for (const k of Object.keys(edge)) edge[k] += n.stats[k];
    burst.push({ config: c.name, requests: lat.length, originRequests: origin.stats.requests, edge, p50Ms: r1(percentile(lat, 50)), p99Ms: r1(percentile(lat, 99)) });
  }

  // Ages add up across tiers: the edge may keep an object only for what is left of its TTL.
  const timers = new VirtualScheduler();
  const origin = new Origin({ timers, materialise: false });
  const cdn = buildCdn({ timers, origin, shield: 'regional', collapsing: true });
  const ages = [];
  for (const [atMs, pop] of [[0, 'fra'], [7000, 'ams'], [9000, 'ams'], [12000, 'ams']]) {
    await timers.run(atMs);
    const res = await timers.settle(() => cdn.request(pop, get('/articles/42')));
    ages.push({ atSec: atMs / 1000, pop, xCache: res.headers['x-cache'], servedBy: res.headers['x-served-by'], age: Number(res.headers.age) });
  }
  return { burst, ages };
}

// ---------------------------------------------------------------------------
// 4. Invalidation
// ---------------------------------------------------------------------------
function purgeWorld({ order = 'inner-first', lossRate = 0, seed = 9 } = {}) {
  const timers = new VirtualScheduler();
  const origin = new Origin({ timers, materialise: false });
  const cdn = buildCdn({ timers, origin, shield: 'regional', collapsing: true });
  const bus = new PurgeBus({ timers, order, lossRate, rand: mulberry32(seed), delayMs: purgeDelays(REGIONS) });
  return { timers, origin, cdn, bus, targets: { shields: [...cdn.shields.values()], pops: cdn.pops } };
}

/** Warms /articles/7 everywhere, edits it at 1 s, purges, and reads it from every PoP every 100 ms for 4 s. */
async function purgeRun(opts, { purge = true, soft = false } = {}) {
  const w = purgeWorld(opts);
  const url = '/articles/7';
  for (const p of w.cdn.pops) await w.timers.settle(() => w.cdn.request(p.id, get(url)));
  await w.timers.run(1000);
  const issuedAt = w.timers.now();
  w.origin.bump(url);
  let result = null;
  if (purge) w.bus.purge(w.targets, { tag: 'article-7', soft }).then((r) => (result = r));
  const reads = [];
  for (let t = 0; t <= 4000; t += 100) {
    for (const p of w.cdn.pops) {
      w.timers.setTimeout(() => w.cdn.request(p.id, get(url)).then((res) => reads.push({ pop: p.id, at: t, version: Number(res.headers['x-version']) })), t);
    }
  }
  await w.timers.run();
  const stale = reads.filter((r) => r.version < 2);
  const perPop = w.cdn.pops.map((p) => {
    const d = result?.deliveries.find((x) => x.id === p.id);
    const s = stale.filter((r) => r.pop === p.id);
    return { pop: p.id, region: p.region, purgedAtMs: d ? Math.round(d.atMs - issuedAt) : null, attempts: d?.attempts ?? 0, staleReads: s.length, lastStaleMs: s.length ? Math.max(...s.map((r) => r.at)) : null };
  });
  return { reads: reads.length, staleReads: stale.length, lastStaleMs: stale.length ? Math.max(...stale.map((r) => r.at)) : null, completedMs: result ? Math.round(result.completedAt - issuedAt) : null, removed: result?.removed ?? 0, perPop };
}

export async function invalidationScenario() {
  // a) What a purge removes.
  const w = purgeWorld();
  for (const p of w.cdn.pops.slice(0, 4)) {
    for (const ae of ['gzip', 'identity']) await w.timers.settle(() => w.cdn.request(p.id, get('/articles/7', { 'accept-encoding': ae })));
    await w.timers.settle(() => w.cdn.request(p.id, get('/articles/8')));
  }
  const byUrl = await w.timers.settle(() => w.bus.purge(w.targets, { host: HOST, url: '/articles/7?utm_source=x' }));
  const byTag = await w.timers.settle(() => w.bus.purge(w.targets, { tag: 'articles' }));
  const removed = { byUrl: { what: 'URL /articles/7 (both encodings, any query noise)', objects: byUrl.removed, ms: Math.round(byUrl.completedAt - byUrl.issuedAt) }, byTag: { what: 'tag "articles" (every article)', objects: byTag.removed, ms: Math.round(byTag.completedAt - byTag.issuedAt) } };

  // b) Stale reads after an edit: TTL only, purge (inner tiers first), soft purge, purge in parallel (bug), lossy control plane.
  const runs = [
    { strategy: 'no purge (TTL 10 s + s-w-r 5 s)', ...(await purgeRun({}, { purge: false })) },
    { strategy: 'purge, shields first then edges', ...(await purgeRun({ order: 'inner-first' })) },
    { strategy: 'soft purge, shields first then edges', ...(await purgeRun({ order: 'inner-first' }, { soft: true })) },
    { strategy: 'purge, all tiers in parallel', ...(await purgeRun({ order: 'parallel' })) },
    { strategy: 'purge, 30% of messages lost (retry 500 ms)', ...(await purgeRun({ order: 'inner-first', lossRate: 0.3 })) },
  ];
  const timeline = runs[1].perPop;
  const strategies = runs.map(({ perPop, ...rest }) => ({ ...rest, worstPop: perPop.reduce((a, b) => (b.staleReads > a.staleReads ? b : a)).pop }));

  // c) Versioned URLs vs changing a file in place: a deploy at 1 s, pages
  //    loaded from every PoP every 100 ms; a page is broken when its HTML
  //    and its script come from different releases.
  const deploys = [];
  for (const mode of ['versioned', 'in place + purge']) {
    const d = purgeWorld();
    const load = async (pop) => {
      const html = await d.cdn.request(pop, get('/en/'));
      const rel = html.headers['x-release'];
      const js = await d.cdn.request(pop, get(mode === 'versioned' ? `/static/app.${rel}.js` : '/static/app.js'));
      return { html: rel, js: js.headers['x-release'] };
    };
    for (const p of d.cdn.pops) await d.timers.settle(() => load(p.id));
    await d.timers.run(1000);
    d.origin.deploy('r9');
    d.bus.purge(d.targets, { tag: 'home' });
    if (mode !== 'versioned') d.bus.purge(d.targets, { tag: 'app-js' });
    const pages = [];
    for (let t = 0; t <= 4000; t += 100) for (const p of d.cdn.pops) d.timers.setTimeout(() => load(p.id).then((x) => pages.push(x)), t);
    await d.timers.run();
    deploys.push({ mode, pages: pages.length, oldRelease: pages.filter((x) => x.html !== 'r9').length, broken: pages.filter((x) => x.html !== x.js).length, originRequests: d.origin.stats.requests });
  }

  // d) What hard and soft purges cost when the purged article did not change (a purge by a broad tag).
  const soft = [];
  for (const mode of ['hard', 'soft']) {
    const s = purgeWorld();
    for (const p of s.cdn.pops) await s.timers.settle(() => s.cdn.request(p.id, get('/articles/7')));
    await s.timers.run(1000);
    const before = { requests: s.origin.stats.requests, bytes: s.origin.stats.bytesOut, notModified: s.origin.stats.notModified };
    await s.timers.settle(() => s.bus.purge(s.targets, { tag: 'article-7', soft: mode === 'soft' }));
    let staleServed = 0;
    for (const p of s.cdn.pops) {
      const res = await s.timers.settle(() => s.cdn.request(p.id, get('/articles/7')));
      if (res.cache === 'stale') staleServed++;
    }
    await s.timers.run();
    soft.push({ mode, originRequests: s.origin.stats.requests - before.requests, originBytes: s.origin.stats.bytesOut - before.bytes, origin304: s.origin.stats.notModified - before.notModified, staleServed });
  }
  return { removed, strategies, timeline, deploys, softPurge: soft };
}

// ---------------------------------------------------------------------------
// 5. Edge compute
// ---------------------------------------------------------------------------
export async function edgeComputeScenario() {
  const clock = { now: () => 1_800_000_000_000 }; // a fixed wall clock (ms)
  const secret = 'lesson-secret';
  const functions = createEdgeFunctions({ secret, clock });
  const w = single({ materialise: true, functions });

  const geo = [];
  for (const country of ['US', 'FR', 'BE', 'DE', 'CH', 'JP', '']) {
    const res = await w.at(0, get('/', { 'x-client-country': country }));
    geo.push({ country: country || '(none)', status: res.status, location: res.headers.location, locale: localeFor(country) });
  }
  const originAfterGeo = w.origin.stats.requests;

  // A/B: 2,000 users, 3 visits each.
  let b = 0;
  let sticky = 0;
  for (let u = 0; u < 2000; u++) {
    const seen = new Set();
    for (let visit = 0; visit < 3; visit++) {
      const res = await w.at(0, get('/landing', { cookie: `uid=u${u}`, 'x-variant': 'B' }));
      seen.add(res.headers['x-variant']);
    }
    if (seen.size === 1) sticky++;
    if (seen.has('B')) b++;
  }
  const ab = { users: 2000, visitsEach: 3, variantB: b, variantBPct: r1((100 * b) / 2000), stickyUsers: sticky, originRequests: w.origin.stats.requests - originAfterGeo, edgeHits: w.node.stats.hit, cachedVariants: w.node.primaries.get(`${HOST}/landing`)?.variants.size ?? 0, bucketOfU1: abBucket('u1') };

  // Signed URLs.
  const nowSec = clock.now() / 1000;
  const path = '/private/report-7.pdf';
  const a = signUrl(path, nowSec + 300, secret);
  const bLink = signUrl(path, nowSec + 600, secret);
  const cases = [
    ['valid link (user A)', a], ['another valid link (user B): same cached copy', bLink],
    ['expired link', signUrl(path, nowSec - 1, secret)], ['tampered signature', a.replace(/sig=.{4}/, 'sig=AAAA')],
    ['signature of another file', signUrl('/private/report-8.pdf', nowSec + 300, secret).replace('report-8', 'report-7')],
    ['no signature', path],
  ];
  const signed = [];
  for (const [label, target] of cases) {
    const res = await w.at(0, get(target));
    signed.push({ case: label, status: res.status, cache: res.cache });
  }
  const direct = await w.timers.settle(() => w.origin.handle(get(path)));
  const signedUrls = { example: a.replace(/sig=.*/, 'sig=...'), cases: signed, originWithoutCdnSecret: direct.status, cacheKey: normaliseUrl(HOST, a).key };

  // Cache poisoning through an unkeyed header.
  const poison = [];
  for (const [label, forward] of [['forward an allowlist (this lesson)', FORWARDED_HEADERS], ['forward every header (the bug)', null]]) {
    const p = single({ materialise: true, ...(forward ? {} : { forwardHeaders: ['accept-encoding', 'x-forwarded-host'] }) });
    await p.at(0, get('/promo', { 'x-forwarded-host': 'evil.example' }));
    const victim = await p.at(1000, get('/promo'));
    poison.push({ setup: label, attackerSent: 'X-Forwarded-Host: evil.example', victimGot: String(victim.body).trim(), victimCache: victim.cache, poisoned: String(victim.body).includes('evil.example') });
  }
  return { geo, originRequestsForRedirects: originAfterGeo, ab, signedUrls, poison, functionCounts: functions.counts };
}

// ---------------------------------------------------------------------------
// 6. Scaling inside a PoP
// ---------------------------------------------------------------------------
async function popRun({ routing = 'hash', hotKeys = null, crashAt = null, requests = 20_000, hotShare = 0 } = {}) {
  const timers = new VirtualScheduler();
  const origin = new Origin({ timers, materialise: false, catalog: { articles: 2000, images: 4000 } });
  const rand = mulberry32(21);
  const up = link(timers, (r) => origin.handle(r), 20);
  const pop = new Pop({
    id: 'fra', region: 'eu', timers, servers: 4, routing, rand, hotKeys,
    makeServer: (id) => new EdgeCache({ name: id, timers, upstream: up, maxBytes: 60e6, maxObjectBytes: 4e6 }),
  });
  const pick = zipf(4000, 0.9);
  let hits = 0;
  let afterCrashHits = 0;
  let afterCrash = 0;
  for (let i = 0; i < requests; i++) {
    if (i === crashAt) pop.servers.get('fra-2').up = false;
    const url = hotShare && rand() < hotShare ? '/live/manifest.m3u8' : `/images/${pick(rand())}.jpg`;
    const res = await timers.settle(() => pop.handle(get(url)));
    await timers.run(timers.now() + 2);
    if (res.cache === 'hit') hits++;
    if (crashAt !== null && i >= crashAt) {
      afterCrash++;
      if (res.cache === 'hit') afterCrashHits++;
    }
  }
  const served = [...pop.served.values()];
  const copies = new Map();
  for (const s of pop.servers.values()) for (const k of s.primaries.keys()) copies.set(k, (copies.get(k) ?? 0) + 1);
  const total = served.reduce((a, c) => a + c, 0);
  return {
    hitPct: r1((100 * hits) / requests), originRequests: origin.stats.requests,
    busiestServerPct: r1((100 * Math.max(...served)) / total), objectsCached: copies.size,
    copiesPerObject: r1([...copies.values()].reduce((a, c) => a + c, 0) / Math.max(1, copies.size)),
    ...(crashAt !== null ? { hitPctAfterCrash: r1((100 * afterCrashHits) / afterCrash), failovers: pop.failovers } : {}),
  };
}

export async function scalingScenario() {
  // a) Keys per server and keys that move.
  const keys = Array.from({ length: 20_000 }, (_, i) => `${HOST}/images/${i}.jpg`);
  const ring = new HashRing(['fra-1', 'fra-2', 'fra-3', 'fra-4'], { vnodes: 160 });
  const before = new Map(keys.map((k) => [k, ring.nodeFor(k)]));
  const perServer = {};
  for (const n of before.values()) perServer[n] = (perServer[n] ?? 0) + 1;
  ring.add('fra-5');
  const movedRing = keys.filter((k) => ring.nodeFor(k) !== before.get(k)).length;
  const mod = (k, n) => (parseInt(k.replace(/\D/g, ''), 10) * 2654435761 >>> 0) % n;
  const movedMod = keys.filter((k) => mod(k, 4) !== mod(k, 5)).length;
  ring.remove('fra-5');
  ring.remove('fra-2');
  const movedOnCrash = keys.filter((k) => ring.nodeFor(k) !== before.get(k)).length;
  const hashing = {
    keys: keys.length, perServer, addServer: { ringMovedPct: r1((100 * movedRing) / keys.length), idealPct: r1(100 / 5), moduloMovedPct: r1((100 * movedMod) / keys.length) },
    serverCrash: { movedPct: r1((100 * movedOnCrash) / keys.length), onlyItsKeys: [...before].filter(([k, n]) => n !== 'fra-2' && ring.nodeFor(k) !== n).length === 0 },
  };
  // b) Routing inside a PoP.
  const routing = [
    { routing: 'random server', ...(await popRun({ routing: 'random' })) },
    { routing: 'consistent hash', ...(await popRun({ routing: 'hash' })) },
  ];
  // c) A hot key (a live manifest at 30% of requests) and a crash.
  const hot = [
    { config: 'hash, hot key on one server', ...(await popRun({ hotShare: 0.3, requests: 8000 })) },
    { config: 'hash + hot key spread over 2 servers', ...(await popRun({ hotShare: 0.3, requests: 8000, hotKeys: { share: 0.05, replicas: 2, windowMs: 200, minRequests: 20 } })) },
  ];
  const crash = await popRun({ crashAt: 10_000 });
  return { hashing, routing, hot, crash: { at: 'request 10,000 of 20,000: server fra-2 stops answering', ...crash } };
}

export async function capacityScenario() {
  return capacityPlan();
}

/** Name -> function, in the order of the README. */
export const SCENARIOS = {
  http_semantics: httpSemanticsScenario,
  cache_keys: cacheKeysScenario,
  tiers: tiersScenario,
  invalidation: invalidationScenario,
  edge_compute: edgeComputeScenario,
  scaling: scalingScenario,
  capacity: capacityScenario,
};

export { describePath };
