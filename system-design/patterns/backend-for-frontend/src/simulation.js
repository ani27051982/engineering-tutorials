/**
 * Deterministic load simulation on a virtual clock (`make load-test`,
 * pinned by tests/regression/golden/load_test.json).
 *
 * It drives the REAL code: MobileBff, WebBff, GenericGateway, DirectClient,
 * ServiceClient (batching, coalescing, caches, deadlines, retries, limiter,
 * breaker), the real services and the real shaping, so every byte count is
 * the length of a real JSON response. What it models is only what one
 * process cannot have: networks and servers.
 *
 * - Links: phone 120 ms round trip at 4 Mbit/s, desktop 40 ms at 50 Mbit/s,
 *   BFF to service 1 ms at 1 Gbit/s; 400 bytes of headers per round trip.
 *   Transfer time is bytes / bandwidth (no sharing between parallel calls).
 * - Each service is a pool of workers with a FIFO queue; its service time
 *   is base + per key + an exponential tail. RECOMMENDATIONS is the slow
 *   one: 8% of its calls take an extra 300 to 2,500 ms (a cold model
 *   shard), and the work goes on even after the caller gave up.
 * - Catalog and pricing fail 0.3% of calls with a 503.
 *
 * Traffic: phones open 60 screens a second, browsers 40, for 30 s; half
 * home screens (one in five is page 2), half product pages with
 * Zipf-popular products; 5,000 users. The same seed gives every
 * configuration the same screens in the same order:
 *
 *   direct      the app calls the services itself (batch endpoints, in parallel waves)
 *   gateway     one generic aggregation gateway for every client
 *   bff-naive   a BFF per client: shaping, deadlines, partial responses; per-key calls (N+1)
 *   bff         + DataLoader batching, singleflight coalescing, per-request and shared caches
 * @module simulation
 *
 * @author Animesh Kumar Dubey
 */

import { FULL, NAIVE } from './client.js';
import { VirtualScheduler, mulberry32 } from './clock.js';
import { makeData, productId } from './data.js';
import { DirectClient } from './direct.js';
import { GenericGateway } from './gateway.js';
import { percentile } from './metrics.js';
import { MobileBff } from './mobile-bff.js';
import { runScreen } from './observability.js';
import { OPS, createServices } from './services.js';
import { encodeCursor } from './shared/display.js';
import { LocalTransport } from './transport.js';
import { WebBff } from './web-bff.js';

/** The modelled traffic, networks and services. */
export const WORKLOAD = Object.freeze({
  seed: 42,
  durationSec: 30,
  products: 2000,
  users: 5000,
  screensPerSec: { mobile: 60, web: 40 },
  productScreenShare: 0.5,
  secondPageShare: 0.2,
  zipfS: 1.1,
  links: {
    mobile: { rttMs: 120, bytesPerMs: 500, headerBytes: 400 }, // 4 Mbit/s
    web: { rttMs: 40, bytesPerMs: 6250, headerBytes: 400 }, // 50 Mbit/s
    dc: { rttMs: 1, bytesPerMs: 125_000, headerBytes: 400 }, // 1 Gbit/s
  },
  services: {
    catalog: { baseMs: 6, perKeyMs: 0.05, tailMs: 3, workers: 64, failRate: 0.003 },
    pricing: { baseMs: 2, perKeyMs: 0.02, tailMs: 1, workers: 64, failRate: 0.003 },
    reviews: { baseMs: 5, perKeyMs: 0.05, tailMs: 3, workers: 64, failRate: 0 },
    recommendations: { baseMs: 25, perKeyMs: 0.2, tailMs: 15, workers: 64, failRate: 0, slowShare: 0.08, slowMinMs: 300, slowMaxMs: 2500 },
  },
});

/** The four ways of building a screen. */
export const CONFIGS = Object.freeze([
  { name: 'direct', label: 'client calls services directly' },
  { name: 'gateway', label: 'one generic gateway' },
  { name: 'bff-naive', label: 'BFF, no batching or coalescing' },
  { name: 'bff', label: 'BFF, batching + coalescing + caches' },
]);

/**
 * Zipf sampler over n items: rank k has weight 1 / k^s.
 * @returns {() => number} index 0..n-1 (0 the most popular)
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
      const mid = (lo + hi) >> 1;
      if (cdf[mid] < u) lo = mid + 1;
      else hi = mid;
    }
    return lo;
  };
}

/** The screens of a run, identical for every configuration. */
export function plan(w = WORKLOAD) {
  const rand = mulberry32(w.seed);
  const order = Array.from({ length: w.products }, (_, i) => i);
  for (let i = order.length - 1; i > 0; i--) {
    const j = Math.floor(rand() * (i + 1));
    [order[i], order[j]] = [order[j], order[i]];
  }
  const popular = zipfSampler(w.products, w.zipfS, rand);
  const screens = [];
  for (const kind of ['mobile', 'web']) {
    let t = 0;
    const rate = w.screensPerSec[kind] / 1000;
    for (;;) {
      t += -Math.log(1 - rand()) / rate;
      if (t >= w.durationSec * 1000) break;
      const userId = `u${Math.floor(rand() * w.users)}`;
      if (rand() < w.productScreenShare) screens.push({ t, kind, screen: 'product', userId, id: productId(order[popular()]) });
      else screens.push({ t, kind, screen: 'home', userId, page: rand() < w.secondPageShare ? 2 : 1 });
    }
  }
  return screens.sort((a, b) => a.t - b.t || (a.kind < b.kind ? -1 : 1));
}

function serviceModel(w, rand) {
  return (service, op, args) => {
    const m = w.services[service];
    const spec = OPS[service][op];
    const keys = spec.batch ? args[spec.batch].length : (args.limit ?? 1);
    let ms = m.baseMs + m.perKeyMs * keys - Math.log(1 - rand()) * m.tailMs;
    if (m.slowShare && rand() < m.slowShare) ms += m.slowMinMs + rand() * (m.slowMaxMs - m.slowMinMs);
    return ms;
  };
}

const r1 = (x) => Math.round(x * 10) / 10;
const r2 = (x) => Math.round(x * 100) / 100;

/**
 * Runs one configuration.
 * @param {{name: string}} config
 * @param {typeof WORKLOAD} [w]
 * @returns {Promise<object>}
 */
export async function simulate(config, w = WORKLOAD) {
  const timers = new VirtualScheduler(0);
  const latencyRand = mulberry32(w.seed + 1);
  const faultRand = mulberry32(w.seed + 2);
  const services = createServices(makeData({ products: w.products }));
  const transport = new LocalTransport({
    services,
    timers,
    latency: serviceModel(w, latencyRand),
    fault: (service) => (faultRand() < w.services[service].failRate ? 'unavailable' : null),
    workers: Object.fromEntries(Object.entries(w.services).map(([s, m]) => [s, m.workers])),
    link: w.links.dc,
  });
  const jitter = mulberry32(w.seed + 3);
  let handlers;
  if (config.name === 'direct') {
    const device = (kind) => new DirectClient({ kind, transport: { request: (s, o, a, opt) => transport.request(s, o, a, { ...opt, link: w.links[kind] }) } });
    handlers = { mobile: device('mobile'), web: device('web') };
  } else if (config.name === 'gateway') {
    const gw = new GenericGateway({ transport, timers });
    handlers = { mobile: gw, web: gw };
  } else {
    const options = config.name === 'bff' ? FULL : NAIVE;
    handlers = {
      mobile: new MobileBff({ transport, timers, options, rand: jitter }),
      web: new WebBff({ transport, timers, options, rand: jitter }),
    };
  }

  const rows = { mobile: [], web: [] };
  const keys = { request_cache: 0, shared_cache: 0, coalesced: 0, fetched: 0 };
  const run = async (s) => {
    const link = w.links[s.kind];
    const h = handlers[s.kind];
    const started = timers.now();
    const row = { roundTrips: 1, bytes: 0, calls: 0, ms: 0, ok: true, partial: false, retries: 0, screen: s.screen };
    try {
      if (config.name === 'direct') {
        const r = s.screen === 'product' ? await h.product({ id: s.id }) : await h.home({ userId: s.userId, page: s.page });
        Object.assign(row, { cost: { roundTrips: r.roundTrips, bytes: r.bytes }, ms: timers.now() - started });
      } else {
        let method;
        let query;
        if (s.screen === 'product') [method, query] = ['product', { id: s.id, userId: s.userId }];
        else if (config.name === 'gateway' || s.kind === 'web') [method, query] = ['products', { userId: s.userId, page: s.page }];
        else [method, query] = ['home', { userId: s.userId, cursor: s.page === 2 ? encodeCursor(10) : null }];
        const r = await runScreen({ bff: h, method, query });
        const bytes = Buffer.byteLength(r.text) + link.headerBytes;
        Object.assign(row, { bytes, calls: r.ctx.stats.calls, retries: r.ctx.stats.retries, ms: r.ms + link.rttMs + bytes / link.bytesPerMs, ok: r.status === 200, partial: r.partial.length > 0 });
        for (const k of Object.keys(keys)) keys[k] += r.ctx.stats.keys[k];
      }
    } catch (err) {
      if (!err.cost) throw err;
      Object.assign(row, { cost: err.cost, ok: false, ms: timers.now() - started });
    }
    rows[s.kind].push(row);
  };
  for (const s of plan(w)) timers.setTimeout(() => void run(s), s.t);
  await timers.run();
  // Direct screens: one call is one round trip. Read the cost now, when the last
  // calls of failed screens are over too.
  for (const kind of ['mobile', 'web']) {
    for (const row of rows[kind].filter((r) => r.cost)) {
      const { roundTrips, bytes } = row.cost;
      Object.assign(row, { roundTrips, calls: roundTrips, bytes: bytes + roundTrips * w.links[kind].headerBytes });
    }
  }

  const summarise = (kind, list) => {
    const ms = list.map((r) => r.ms);
    const sum = (k) => list.reduce((t, r) => t + r[k], 0);
    return {
      config: config.name,
      client: kind,
      screens: list.length,
      roundTripsPerScreen: r2(sum('roundTrips') / list.length),
      bytesPerScreen: Math.round(sum('bytes') / list.length),
      p50Ms: r1(percentile(ms, 50)),
      p95Ms: r1(percentile(ms, 95)),
      p99Ms: r1(percentile(ms, 99)),
      downstreamCallsPerScreen: r2(sum('calls') / list.length),
      partialPct: r1((100 * list.filter((r) => r.partial).length) / list.length),
      errorPct: r1((100 * list.filter((r) => !r.ok).length) / list.length),
      retries: sum('retries'),
    };
  };
  return {
    config: config.name,
    rows: ['mobile', 'web'].map((k) => summarise(k, rows[k])),
    downstream: Object.fromEntries(Object.entries(transport.stats.byService).sort().map(([s, v]) => [s, { calls: v.calls, keys: v.keys }])),
    keys: config.name.startsWith('bff') ? keys : null,
    virtualSeconds: r1(timers.now() / 1000),
  };
}

/**
 * Runs every configuration.
 * @param {typeof WORKLOAD} [w]
 * @returns {Promise<{workload: object, results: object[], downstream: object, keys: object}>}
 */
export async function runAll(w = WORKLOAD) {
  const results = [];
  const downstream = {};
  const keys = {};
  for (const c of CONFIGS) {
    const r = await simulate(c, w);
    results.push(...r.rows);
    downstream[c.name] = r.downstream;
    if (r.keys) keys[c.name] = r.keys;
  }
  return { workload: { ...w, screens: plan(w).length }, results, downstream, keys };
}
