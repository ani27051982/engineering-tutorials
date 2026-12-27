/**
 * The worked examples behind the regression golden files. The generator
 * (generate-golden.js) writes their output to tests/regression/golden, the
 * regression test runs them again and compares, and `make run-all` prints
 * them. Everything runs on a virtual clock with fixed service latencies,
 * so every number is reproducible.
 * @module scenarios
 *
 * @author Animesh Kumar Dubey
 */

import { capacityTable } from '../src/capacity.js';
import { FULL } from '../src/client.js';
import { VirtualScheduler, mulberry32 } from '../src/clock.js';
import { checkContract } from '../src/contracts.js';
import { makeData } from '../src/data.js';
import { DirectClient } from '../src/direct.js';
import { GenericGateway } from '../src/gateway.js';
import { percentile } from '../src/metrics.js';
import { MobileBff } from '../src/mobile-bff.js';
import { runScreen } from '../src/observability.js';
import { HashRing, HotKeyDetector, InstancePool, fnv1a32 } from '../src/scaling.js';
import { createServices } from '../src/services.js';
import { DISPLAY_LIB_VERSION, discountPercent } from '../src/shared/display.js';
import { runAll, zipfSampler } from '../src/simulation.js';
import { LocalTransport } from '../src/transport.js';
import { WebBff } from '../src/web-bff.js';

/** Fixed service times (ms) used by the examples unless one overrides them. */
export const BASE_LATENCY = Object.freeze({ catalog: 10, pricing: 5, reviews: 12, recommendations: 30 });

/**
 * A virtual clock, the four services and a transport with fixed latencies.
 * @param {{latency?: object, data?: object, link?: object}} [o]
 */
export function makeWorld({ latency = BASE_LATENCY, data = makeData(), link = { rttMs: 1, bytesPerMs: 125_000 } } = {}) {
  const timers = new VirtualScheduler(0);
  const services = createServices(data);
  const lat = { ...latency };
  const transport = new LocalTransport({ services, timers, latency: (s) => lat[s], link });
  return { timers, services, transport, latency: lat, data };
}

const keysOf = (o) => Object.keys(o).length;
const size = (v) => Buffer.byteLength(JSON.stringify(v));

/** 1. The same two screens shaped for a phone, a browser and everyone. */
export async function shapingScenario() {
  const { timers, transport, services } = makeWorld();
  const mobile = new MobileBff({ transport, timers });
  const web = new WebBff({ transport, timers });
  const gateway = new GenericGateway({ transport, timers });
  const run = (bff, method, query) => timers.settle(() => runScreen({ bff, method, query }));
  const rows = [];
  const add = (client, screen, r, extra) => rows.push({ client, screen, status: r.status, bytes: Buffer.byteLength(r.text), ...extra });

  const mHome = await run(mobile, 'home', { userId: 'ana' });
  add('mobile BFF v2', 'home', mHome, { items: mHome.body.items.length, fieldsPerCard: keysOf(mHome.body.items[0]), pagination: 'cursor', roundTrips: 1 });
  const mHome1 = await run(mobile, 'homeV1', { page: 1 });
  add('mobile BFF v1', 'home', mHome1, { items: mHome1.body.products.length, fieldsPerCard: keysOf(mHome1.body.products[0]), pagination: 'page number', roundTrips: 1 });
  const wHome = await run(web, 'products', { userId: 'ana' });
  add('web BFF', 'home', wHome, { items: wHome.body.items.length, fieldsPerCard: keysOf(wHome.body.items[0]), pagination: 'page number + totals', roundTrips: 1 });
  const gHome = await run(gateway, 'products', { userId: 'ana' });
  add('generic gateway', 'home', gHome, { items: gHome.body.items.length, fieldsPerCard: keysOf(gHome.body.items[0]), pagination: 'page number', roundTrips: 1 });

  const direct = new DirectClient({ kind: 'mobile', transport: new LocalTransport({ services }) });
  const dHome = await direct.home({ userId: 'ana' });
  rows.push({ client: 'mobile app, no BFF', screen: 'home', status: 200, bytes: dHome.bytes, items: dHome.body.page.list.items.length, fieldsPerCard: keysOf(dHome.body.page.list.items[0]) + 2, pagination: 'offset', roundTrips: dHome.roundTrips });

  const mProd = await run(mobile, 'product', { id: 'p0042', userId: 'ana' });
  add('mobile BFF v2', 'product', mProd, { roundTrips: 1 });
  const wProd = await run(web, 'product', { id: 'p0042', userId: 'ana' });
  add('web BFF', 'product', wProd, { roundTrips: 1 });
  const gProd = await run(gateway, 'product', { id: 'p0042', userId: 'ana' });
  add('generic gateway', 'product', gProd, { roundTrips: 1 });
  const dProd = await direct.product({ id: 'p0042' });
  rows.push({ client: 'mobile app, no BFF', screen: 'product', status: 200, bytes: dProd.bytes, roundTrips: dProd.roundTrips });

  return {
    rows,
    mobileCard: mHome.body.items[0],
    webCard: { ...wHome.body.items[0], blurb: `${wHome.body.items[0].blurb.slice(0, 40)}...` },
    rawProductFields: Object.keys(gProd.body).filter((k) => !['price', 'reviewSummary', 'reviews', 'reviewTotal', 'similar'].includes(k)),
    mobileProduct: { ...mProd.body, topReview: mProd.body.topReview && { ...mProd.body.topReview, text: `${mProd.body.topReview.text.slice(0, 30)}...` }, similar: mProd.body.similar.length },
    mobileNextCursor: mHome.body.next,
  };
}

/** 2. Fan-out with per-call deadlines, an overall budget and partial responses. */
export async function deadlinesScenario() {
  const cases = [
    { name: 'all services healthy', slow: {} },
    { name: 'recommendations 600 ms', slow: { recommendations: 600 } },
    { name: 'recommendations 2,000 ms', slow: { recommendations: 2000 } },
    { name: 'reviews 400 ms', slow: { reviews: 400 } },
    { name: 'catalog 900 ms (critical)', slow: { catalog: 900 } },
  ];
  const out = [];
  for (const c of cases) {
    for (const [client, make, method] of [
      ['mobile BFF', (w) => new MobileBff({ transport: w.transport, timers: w.timers }), 'product'],
      ['web BFF', (w) => new WebBff({ transport: w.transport, timers: w.timers }), 'product'],
      ['generic gateway', (w) => new GenericGateway({ transport: w.transport, timers: w.timers }), 'product'],
    ]) {
      const w = makeWorld({ latency: { ...BASE_LATENCY, ...c.slow } });
      const bff = make(w);
      const r = await w.timers.settle(() => runScreen({ bff, method, query: { id: 'p0042', userId: 'ana' } }));
      out.push({ case: c.name, client, status: r.status, ms: Math.round(r.ms * 10) / 10, partial: r.partial, calls: r.ctx.stats.calls });
    }
  }
  return { latencyMs: BASE_LATENCY, budgets: { mobile: 800, web: 1000, gatewayPerCall: 1000 }, results: out };
}

/** 3. Singleflight, DataLoader batching (N+1) and the caches. */
export async function coalescingScenario() {
  // a) A cache stampede: 20 phones open the same product at the same moment, cold cache.
  const stampede = {};
  for (const [name, coalescing] of [['without coalescing', false], ['with coalescing', true]]) {
    const w = makeWorld();
    const bff = new MobileBff({ transport: w.transport, timers: w.timers, options: { ...FULL, sharedCache: false, coalescing } });
    const rs = await w.timers.settle(() => Promise.all(Array.from({ length: 20 }, (_, i) => runScreen({ bff, method: 'product', query: { id: 'p0042', userId: `u${i}` } }))));
    stampede[name] = { screens: rs.length, ok: rs.filter((r) => r.status === 200).length, downstreamCalls: w.transport.stats.calls, byService: Object.fromEntries(Object.entries(w.transport.stats.byService).sort().map(([s, v]) => [s, v.calls])) };
  }
  // b) N+1: one web product page, 12 similar products, each needing product + price + rating.
  const nPlusOne = {};
  for (const [name, batching] of [['one call per key (N+1)', false], ['DataLoader batching', true]]) {
    const w = makeWorld();
    const bff = new WebBff({ transport: w.transport, timers: w.timers, options: { ...FULL, sharedCache: false, coalescing: false, batching } });
    const r = await w.timers.settle(() => runScreen({ bff, method: 'product', query: { id: 'p0042', userId: 'ana' } }));
    nPlusOne[name] = { downstreamCalls: w.transport.stats.calls, keys: w.transport.stats.keys, ms: Math.round(r.ms * 10) / 10, byService: Object.fromEntries(Object.entries(w.transport.stats.byService).sort().map(([s, v]) => [s, v.ops])) };
  }
  // c) The shared cache: the same product page again after 1 s (within the TTLs) and after 11 s.
  const w = makeWorld();
  const bff = new WebBff({ transport: w.transport, timers: w.timers });
  const visits = [];
  for (const at of [0, 1000, 11_000]) {
    await w.timers.run(at);
    const before = w.transport.stats.calls;
    const r = await w.timers.settle(() => runScreen({ bff, method: 'product', query: { id: 'p0042', userId: 'ana' } }));
    visits.push({ atMs: at, downstreamCalls: w.transport.stats.calls - before, keys: r.ctx.stats.keys, ms: Math.round(r.ms * 10) / 10 });
  }
  // d) Per-request cache: a web home page whose recommendations overlap the page itself.
  const w2 = makeWorld();
  const web = new WebBff({ transport: w2.transport, timers: w2.timers, options: { ...FULL, sharedCache: false, coalescing: false } });
  const ctx = web.context();
  await w2.timers.settle(async () => {
    await Promise.all([web.clients.catalog.loadMany(ctx, 'getMany', ['p0001', 'p0002', 'p0003']), web.clients.catalog.loadMany(ctx, 'getMany', ['p0002', 'p0003', 'p0004'])]);
  });
  return {
    stampede,
    nPlusOne,
    sharedCacheTtlMs: { catalogProduct: 5000, price: 1000, reviewSummary: 5000, reviewList: 5000, similar: 10_000 },
    sharedCache: visits,
    perRequestCache: { asked: 6, distinct: 4, keys: ctx.stats.keys, batchCalls: w2.transport.stats.calls },
  };
}

/** 4. Consistency: read-your-writes for reviews, bounded staleness for prices, idempotent writes. */
export async function consistencyScenario() {
  const w = makeWorld();
  // Three stateless web BFF instances behind a load balancer, each with its own cache.
  const a = new WebBff({ transport: w.transport, timers: w.timers });
  const b = new WebBff({ transport: w.transport, timers: w.timers });
  const c = new WebBff({ transport: w.transport, timers: w.timers });
  const view = async (bff, minVersions) => {
    const r = await w.timers.settle(() => runScreen({ bff, method: 'product', query: { id: 'p0042', userId: 'ana' }, req: { minVersions } }));
    return { reviews: r.body.rating.count, newest: r.body.reviews.items[0].author };
  };
  const steps = [];
  steps.push({ step: 'instances A, B and C render p0042 (each caches it)', a: await view(a), b: await view(b), c: await view(c) });
  await w.timers.run(200);
  const post = await w.timers.settle(() => runScreen({ bff: a, method: 'addReview', query: { id: 'p0042', userId: 'zoe', stars: 5, text: 'Great on long walks.', idempotencyKey: 'k-1' } }));
  const token = post.body.consistencyToken;
  steps.push({ step: 'zoe posts a review through A', consistencyToken: token, duplicate: post.body.duplicate });
  steps.push({ step: 'zoe reloads, lands on A (local cache invalidated)', a: await view(a) });
  steps.push({ step: 'zoe reloads, lands on B, no token (anomaly: stale read)', b: await view(b) });
  const tokens = new Map([[`reviews:p0042`, Number(token.split(':')[2])]]);
  steps.push({ step: 'zoe reloads, lands on B, sends the token (read-your-writes)', b: await view(b, tokens) });
  // The token read stored the fresh answer in B's shared cache: B is fresh for everyone now.
  steps.push({ step: 'another user lands on B, no token (zoe refreshed B)', b: await view(b) });
  steps.push({ step: 'another user lands on C, no token (stale until the TTL)', c: await view(c) });
  const retry = await w.timers.settle(() => runScreen({ bff: b, method: 'addReview', query: { id: 'p0042', userId: 'zoe', stars: 5, text: 'Great on long walks.', idempotencyKey: 'k-1' } }));
  steps.push({ step: 'the app retries the POST (same Idempotency-Key) through B', duplicate: retry.body.duplicate, sameReview: retry.body.review.id === post.body.review.id });
  await w.timers.run(5_200);
  steps.push({ step: 'after the 5 s TTL, C without a token', c: await view(c) });

  // Prices: bounded staleness (TTL 1 s), never stale at checkout (pricing re-reads there).
  const w2 = makeWorld();
  const mobile = new MobileBff({ transport: w2.transport, timers: w2.timers });
  const price = async () => (await w2.timers.settle(() => runScreen({ bff: mobile, method: 'product', query: { id: 'p0042', userId: 'ana' } }))).body.price;
  const timeline = [{ atMs: 0, shown: await price() }];
  w2.services.pricing.handle('set', { productId: 'p0042', amountCents: 1999 });
  for (const at of [500, 900, 1100]) {
    await w2.timers.run(at);
    timeline.push({ atMs: at, shown: await price() });
  }
  return { reviews: steps, priceChangedAtMs: 0, priceTtlMs: 1000, priceTimeline: timeline };
}

/** 5. Ownership and versioning: two API versions, consumer contracts, the duplication trap. */
export async function ownershipScenario() {
  const { timers, transport, services, data } = makeWorld();
  const mobile = new MobileBff({ transport, timers });
  const v1 = await timers.settle(() => runScreen({ bff: mobile, method: 'homeV1', query: { page: 1 } }));
  const v2 = await timers.settle(() => runScreen({ bff: mobile, method: 'home', query: { userId: 'ana' } }));
  const versions = {
    v1: { card: v1.body.products[0], perPage: v1.body.products.length, bytes: Buffer.byteLength(v1.text) },
    v2: { card: v2.body.items[0], perPage: v2.body.items.length, bytes: Buffer.byteLength(v2.text) },
  };

  // Provider verification: every operation's real answer against the consumer contracts.
  const samples = {
    'catalog.list': ['catalog', 'list', { offset: 0, limit: 3 }],
    'catalog.getMany': ['catalog', 'getMany', { ids: ['p0001', 'p0002'] }],
    'pricing.getMany': ['pricing', 'getMany', { ids: ['p0001'] }],
    'reviews.summaries': ['reviews', 'summaries', { ids: ['p0001'] }],
    'reviews.list': ['reviews', 'list', { productId: 'p0001', limit: 2 }],
    'recommendations.forUser': ['recommendations', 'forUser', { userId: 'ana', limit: 3 }],
    'recommendations.similar': ['recommendations', 'similar', { productId: 'p0001', limit: 3 }],
  };
  const verification = Object.entries(samples).map(([name, [s, op, args]]) => ({ contract: name, violations: checkContract(name, JSON.parse(JSON.stringify(services[s].handle(op, args)))).length }));
  // The pricing team renames amountCents to priceCents.
  const renamed = JSON.parse(JSON.stringify(services.pricing.handle('getMany', { ids: ['p0001'] })));
  for (const p of renamed.items) {
    p.priceCents = p.amountCents;
    delete p.amountCents;
  }
  const brokenProvider = { ...services, pricing: { name: 'pricing', handle: () => renamed } };
  const w2 = new VirtualScheduler(0);
  const brokenBff = new MobileBff({ transport: new LocalTransport({ services: brokenProvider }), timers: w2 });
  const atRuntime = await w2.settle(() => runScreen({ bff: brokenBff, method: 'product', query: { id: 'p0001', userId: 'ana' } }));

  // The duplication trap: the mobile team's copy of the discount rule drifted (floor instead of round).
  const drifted = (list, amount) => (amount >= list ? 0 : Math.floor((100 * (list - amount)) / list));
  let discounted = 0;
  let disagree = 0;
  for (const p of data.prices.values()) {
    if (p.amountCents >= p.listCents) continue;
    discounted++;
    if (drifted(p.listCents, p.amountCents) !== discountPercent(p.listCents, p.amountCents)) disagree++;
  }
  return {
    versions,
    contracts: {
      providerVerification: verification,
      renamedField: { contract: 'pricing.getMany', violations: checkContract('pricing.getMany', renamed) },
      atRuntime: { status: atRuntime.status, error: atRuntime.body.error },
    },
    duplication: {
      products: data.products.length,
      discounted,
      options: [
        { option: 'copy of the rule in each BFF', disagreeing: disagree, deploysPerRuleChange: 2, note: 'mobile rounded down, web rounded half up' },
        { option: 'shared library (both on the same version)', disagreeing: 0, deploysPerRuleChange: 2, note: `@shop/bff-display ${DISPLAY_LIB_VERSION}` },
        { option: 'shared library during a rollout (1.4 vs 1.5)', disagreeing: disagree, deploysPerRuleChange: 2, note: 'until the second BFF redeploys' },
        { option: 'rule in the pricing service (a discountPct field)', disagreeing: 0, deploysPerRuleChange: 1, note: 'one more field in the contract' },
      ],
    },
  };
}

/** 6. Scaling: stateless instances, the shared cache ring, hot keys, concurrency limits. */
export async function scalingScenario() {
  // a) Three stateless mobile BFF instances; i2 dies at 1.5 s; i3 is added at 2 s.
  const w = makeWorld();
  const make = (id) => Object.assign(new MobileBff({ transport: w.transport, timers: w.timers }), { id, dead: false });
  const pool = new InstancePool([make('i0'), make('i1'), make('i2')]);
  const rand = mulberry32(5);
  const results = [];
  for (let k = 0; k < 300; k++) {
    w.timers.setTimeout(() => {
      if (k === 150) pool.members[2].instance.dead = true;
      if (k === 200) pool.add(make('i3'));
      const id = `p${String(1 + Math.floor(rand() * 50)).padStart(4, '0')}`;
      void pool.run(async (bff) => {
        if (bff.dead) throw Object.assign(new Error('connection reset'), { instanceDown: true });
        return runScreen({ bff, method: 'product', query: { id, userId: 'ana' } });
      }).then((r) => results.push(r.status), () => results.push('failed'));
    }, k * 10);
  }
  await w.timers.run();
  const instances = pool.members.map((m) => ({ id: m.instance.id, up: m.up, served: m.served, failedUnderIt: m.failed }));

  // b) The shared cache tier on a consistent-hash ring.
  const keys = Array.from({ length: 20_000 }, (_, i) => `catalog/getMany#p${String(i).padStart(5, '0')}`);
  const shards = Array.from({ length: 8 }, (_, i) => `cache-${i}`);
  const ring = new HashRing(shards);
  const before = keys.map((k) => ring.nodeFor(k));
  ring.add('cache-8');
  const movedRing = keys.filter((k, i) => ring.nodeFor(k) !== before[i]).length;
  const movedModulo = keys.filter((k) => fnv1a32(k) % 8 !== fnv1a32(k) % 9).length;
  const perShard = new Map();
  for (const k of keys) perShard.set(ring.nodeFor(k), (perShard.get(ring.nodeFor(k)) ?? 0) + 1);
  const loads = [...perShard.values()];
  const meanLoad = keys.length / 9;

  // c) A hot product: 20,000 reads in 1 s with Zipf skew (s = 1.2) over 2,000 products.
  const t2 = new VirtualScheduler(0);
  const detector = new HotKeyDetector(t2, { windowMs: 1000, share: 0.02, minReads: 50 });
  const zrand = mulberry32(9);
  const pick = zipfSampler(2000, 1.2, zrand);
  const reads = (n) => Array.from({ length: n }, () => `p${String(pick() + 1).padStart(4, '0')}`);
  const shardReads = (list, near) => {
    const r = new Map();
    let fromNear = 0;
    for (const k of list) {
      if (near(k)) {
        fromNear++;
        continue;
      }
      const s = ring.nodeFor(`catalog/getMany#${k}`);
      r.set(s, (r.get(s) ?? 0) + 1);
    }
    const v = [...r.values()];
    return { busiestShard: Math.max(...v), meanShard: Math.round(v.reduce((a, b) => a + b, 0) / 9), servedFromNearCache: fromNear };
  };
  for (const k of reads(20_000)) detector.record(k);
  t2.t = 1000;
  const second = reads(20_000);
  const hotKeys = [...new Set(second.filter((k) => detector.isHot(k)))].sort();
  // With 12 instances and a 1 s near-cache TTL, a hot key costs the shard 12 reads a second.
  const instancesCount = 12;
  // Each instance's near cache misses once per hot key (per TTL), then serves it locally.
  const misses = new Map();
  const withNear = shardReads(second, (k) => {
    if (!detector.isHot(k)) return false;
    const n = misses.get(k) ?? 0;
    if (n >= instancesCount) return true;
    misses.set(k, n + 1);
    return false;
  });
  const hottest = second.reduce((m, k) => m.set(k, (m.get(k) ?? 0) + 1), new Map());
  const top = [...hottest.entries()].sort((x, y) => y[1] - x[1])[0];

  // d) Protecting a sick downstream: recommendations has 8 workers and slows to 100 ms
  // (it can serve 80 calls a second) while 200 product screens a second arrive.
  const limits = [];
  for (const [name, limiter] of [['no limit', null], ['limit 8 in flight, no queue', { maxInFlight: 8, maxQueue: 0 }]]) {
    const timers = new VirtualScheduler(0);
    const services = createServices(makeData());
    const transport = new LocalTransport({ services, timers, latency: (s) => (s === 'recommendations' ? 100 : BASE_LATENCY[s]), workers: { recommendations: 8 }, link: { rttMs: 1, bytesPerMs: 125_000 } });
    const bff = new MobileBff({ transport, timers, options: { ...FULL, sharedCache: false, limiter, breaker: null } });
    const ms = [];
    let partial = 0;
    let peakQueue = 0;
    for (let k = 0; k < 200; k++) {
      timers.setTimeout(() => {
        void runScreen({ bff, method: 'product', query: { id: `p${String(1 + k).padStart(4, '0')}`, userId: 'ana' } }).then((r) => {
          ms.push(r.ms);
          if (r.partial.length) partial++;
        });
        peakQueue = Math.max(peakQueue, transport.queued('recommendations'));
      }, k * 5);
    }
    await timers.run();
    const recs = transport.stats.byService.recommendations.calls;
    limits.push({ config: name, screens: ms.length, partialPct: Math.round((100 * partial) / ms.length), p99Ms: Math.round(percentile(ms, 99) * 10) / 10, recsCallsSent: recs, recsPeakQueue: peakQueue, recsBusyUntilMs: Math.round(timers.now()) });
  }

  return {
    instances: { results: { ok: results.filter((s) => s === 200).length, failed: results.filter((s) => s !== 200).length, retriedOnAnotherInstance: pool.retried }, members: instances, crashAt: 'screen 150 (1.5 s)', addedAt: 'screen 200 (2 s)' },
    cacheRing: { keys: keys.length, shardsBefore: 8, shardsAfter: 9, movedPct: Math.round((1000 * movedRing) / keys.length) / 10, idealPct: Math.round(1000 / 9) / 10, moduloMovedPct: Math.round((1000 * movedModulo) / keys.length) / 10, busiestShardPctOfMean: Math.round((1000 * Math.max(...loads)) / meanLoad) / 10 },
    hotKeys: { readsPerSecond: 20_000, products: 2000, zipfS: 1.2, hottest: { key: top[0], sharePct: Math.round((1000 * top[1]) / second.length) / 10 }, detected: hotKeys.length, instances: instancesCount, withoutNearCache: shardReads(second, () => false), withNearCache: withNear },
    concurrencyLimit: limits,
  };
}

/** The capacity estimate. */
export function capacityScenario() {
  return capacityTable();
}

/** The load simulation (also printed by make load-test). */
export async function loadTestScenario() {
  return runAll();
}

/**
 * Every golden file: name -> value.
 * @param {{withLoadTest?: boolean}} [o]
 */
export async function all({ withLoadTest = true } = {}) {
  const out = {
    shaping: await shapingScenario(),
    deadlines: await deadlinesScenario(),
    coalescing_batching: await coalescingScenario(),
    consistency: await consistencyScenario(),
    ownership: await ownershipScenario(),
    scaling: await scalingScenario(),
    capacity: capacityScenario(),
  };
  if (withLoadTest) out.load_test = await loadTestScenario();
  return out;
}

