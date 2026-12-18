/**
 * The load simulation, on a virtual clock (`SimClock`). It drives the real
 * platform, async invoker, queue, poller and handlers with a modelled
 * workload, so every number is the same on every machine.
 *
 * Part A, spiky API traffic (`runSpiky`): GET /api/products/{id} through
 * the gateway to `get-product` (512 MB, a 180 to 340 ms init, about 50 ms
 * of handler). Poisson arrivals at 200 requests a second, two spikes of
 * 3,000 a second for 20 s (the second after 6 quiet minutes, so the
 * function has scaled to zero), and 0.2% of requests hit a slow
 * dependency (+5 s, past the 3 s timeout). Seven configurations: on
 * demand; 200 provisioned; reserved 150 as a cap; a noisy neighbour (a
 * batch job invoked asynchronously that wants 1,600 concurrent executions)
 * without and with a reservation for the API; and an always-on container
 * fleet sized for the base load and for the peak. Latency percentiles are
 * over successful requests; throttles (429) and errors are counted apart.
 *
 * Part B, queue consumers (`runQueue`): 2,000 messages a second for 60 s
 * into a queue of 8 partitions, keyed by customer (Zipf), consumed in
 * batches of 10; 2% of batches fail once (a downstream blip). Unordered
 * with 32 concurrent batches against ordered lanes (8 x 1, 8 x 4), a
 * scale-up from 8 to 32 consumers that rebalances the lanes, and one hot
 * customer with 25% of the traffic. The handler applies each record as a
 * last-write-wins update and counts the records applied after a newer one
 * of the same key (the anomaly per-key ordering prevents).
 * @module simulation
 *
 * @author Animesh Kumar Dubey
 */

import { AsyncInvoker } from './async.js';
import { expSample, mulberry32, SimClock, zipf } from './clock.js';
import { PRICES, usageCost } from './cost.js';
import { createServices, functionDefs, productId } from './functions.js';
import { percentile } from './metrics.js';
import { Platform } from './platform.js';
import { EventSourceMapping, MessageQueue } from './queue.js';

const r2 = (x) => Math.round(x * 100) / 100;
const r4 = (x) => Math.round(x * 10_000) / 10_000;
const pct = (a, b) => (b === 0 ? 0 : r2((100 * a) / b));

/** Part A workload. Phases: [startSec, endSec, requests per second]. */
export const SPIKY = Object.freeze({
  seed: 42,
  phases: [[0, 60, 200], [60, 80, 3000], [80, 240, 200], [240, 600, 0], [600, 620, 3000], [620, 720, 200]],
  drainSec: 30, products: 500, slowRate: 0.002, slowExtraMs: 5000, accountLimit: 1000,
  report: { perSec: 600, windows: [[50, 110], [590, 650]] },
  fleet: { vcpu: 1, memoryGb: 2, shedAfterMs: 3000 },
});

/** Part A configurations. */
export const SPIKY_CONFIGS = Object.freeze([
  { name: 'on demand', kind: 'faas' },
  { name: 'provisioned 200', kind: 'faas', provisioned: 200 },
  { name: 'reserved 150 (a cap)', kind: 'faas', reserved: 150 },
  { name: 'noisy neighbour, no reservation', kind: 'faas', noisy: true },
  { name: 'noisy neighbour, API reserved 500', kind: 'faas', noisy: true, reserved: 500 },
  { name: 'fleet of 6 containers (base load)', kind: 'fleet', containers: 6 },
  { name: 'fleet of 60 containers (peak)', kind: 'fleet', containers: 60 },
]);

/** Calls `fn(t)` at every Poisson arrival of the piecewise-constant rate. */
function arrivals(clock, phases, rand, fn) {
  const step = (t, i) => {
    while (i < phases.length) {
      const [, end, rate] = phases[i];
      if (rate > 0) {
        const next = t + expSample(rand, 1000 / rate);
        if (next < end * 1000) {
          clock.after(next - clock.now(), () => {
            fn(next);
            step(next, i);
          });
          return;
        }
      }
      i++;
      if (i < phases.length) t = phases[i][0] * 1000;
    }
  };
  step(phases[0][0] * 1000, 0);
}

/** The API function of part A: get-product with a slow dependency for some requests. */
function apiDef() {
  const services = createServices({ clock: { now: () => 0 }, products: SPIKY.products });
  const def = functionDefs({ profile: 'sim', services }).find((d) => d.name === 'get-product');
  const base = def.model;
  return {
    services,
    def: { ...def, usesDb: false, model: (e, rand) => {
      const m = base(e, rand);
      if (e.slow) m.ioMs += SPIKY.slowExtraMs;
      return m;
    } },
    report: functionDefs({ profile: 'sim', services }).find((d) => d.name === 'report'),
  };
}

function summarise(name, lat, coldLat, warmLat, counts, extra) {
  return {
    config: name, requests: counts.requests, okPct: pct(counts.ok, counts.requests), throttledPct: pct(counts.throttled, counts.requests),
    errorPct: pct(counts.error, counts.requests), coldStarts: counts.cold, coldPct: pct(counts.cold, counts.requests),
    p50Ms: r2(percentile(lat, 50)), p95Ms: r2(percentile(lat, 95)), p99Ms: r2(percentile(lat, 99)), p999Ms: r2(percentile(lat, 99.9)),
    warmP99Ms: r2(percentile(warmLat, 99)), coldP50Ms: r2(percentile(coldLat, 50)), ...extra,
  };
}

/** One serverless configuration of part A. */
function runFaas(cfg, withSeries) {
  const clock = new SimClock();
  const { services, def, report } = apiDef();
  const platform = new Platform({ clock, rand: mulberry32(SPIKY.seed + 1), accountLimit: SPIKY.accountLimit, services });
  platform.register(def);
  if (cfg.reserved || cfg.provisioned) platform.setConcurrency('get-product', { reserved: cfg.reserved ?? null, provisioned: cfg.provisioned ?? 0 });
  const rand = mulberry32(SPIKY.seed);
  const lat = [];
  const coldLat = [];
  const warmLat = [];
  const counts = { requests: 0, ok: 0, throttled: 0, error: 0, cold: 0 };
  const series = [];
  let bucket = { arrivals: 0, cold: 0, throttled: 0, maxConcurrency: 0 };
  let invoker = null;
  if (cfg.noisy) {
    platform.register(report);
    invoker = new AsyncInvoker({ platform, clock, rand: mulberry32(SPIKY.seed + 2) });
    for (const [s, e] of SPIKY.report.windows) arrivals(clock, [[s, e, SPIKY.report.perSec]], mulberry32(SPIKY.seed + 3 + s), () => invoker.invoke('report', {}));
  }
  arrivals(clock, SPIKY.phases, rand, () => {
    counts.requests++;
    bucket.arrivals++;
    const event = { productId: productId(1 + Math.floor(rand() * SPIKY.products)), slow: rand() < SPIKY.slowRate };
    platform.invoke('get-product', event, { source: 'gateway' }, (r) => {
      if (r.outcome === 'throttled') {
        counts.throttled++;
        bucket.throttled++;
        return;
      }
      if (r.coldStart) {
        counts.cold++;
        bucket.cold++;
      }
      if (r.outcome !== 'ok') {
        counts.error++;
        return;
      }
      counts.ok++;
      lat.push(r.latencyMs);
      (r.coldStart ? coldLat : warmLat).push(r.latencyMs);
    });
  });
  const endMs = (SPIKY.phases.at(-1)[1] + SPIKY.drainSec) * 1000;
  // Sample the account's concurrency every 100 ms; keep 5 s buckets for the chart.
  const sample = () => {
    const c = platform.accountUsage();
    if (c > bucket.maxConcurrency) bucket.maxConcurrency = c;
    const t = clock.now();
    if (t % 5000 === 0 && t > 0) {
      const inst = platform.fns.get('get-product').instances.size;
      series.push({ t: t / 1000, rps: bucket.arrivals / 5, maxConcurrency: bucket.maxConcurrency, instances: inst, cold: bucket.cold, throttled: bucket.throttled });
      bucket = { arrivals: 0, cold: 0, throttled: 0, maxConcurrency: 0 };
    }
    if (t < endMs) clock.after(100, sample);
  };
  clock.after(100, sample);
  clock.run(endMs);
  const s = platform.stats('get-product');
  const cost = usageCost({ invocations: s.invocations - s.throttled, gbSeconds: s.gbSeconds, provisionedGbSeconds: s.provisionedGbSeconds, provisionedDurationGbSeconds: s.provisionedDurationGbSeconds, gatewayRequests: counts.requests });
  const out = summarise(cfg.name, lat, coldLat, warmLat, counts, {
    throttleReasons: s.throttles, peakConcurrency: s.peakConcurrency, peakInstances: s.peakInstances, instancesCreated: s.instancesCreated,
    scaledToZero: s.destroyed.idle, resetAfterTimeout: s.destroyed.timeout, gbSeconds: s.gbSeconds, provisionedGbSeconds: s.provisionedGbSeconds,
    costUsd: r4(cost.total), costPerMillion: r2((cost.total / counts.requests) * 1e6),
  });
  if (invoker) {
    const rs = platform.stats('report');
    out.neighbour = { accepted: invoker.stats.accepted, succeeded: invoker.stats.succeeded, throttleRetries: invoker.stats.throttleRetries, deadLettered: invoker.stats.deadLettered, peakConcurrency: rs.peakConcurrency };
  }
  if (withSeries) out.series = series;
  platform.stop();
  return out;
}

/**
 * The container fleet: each container has one vCPU that runs the CPU part
 * of requests one at a time (FIFO) and overlaps their I/O, as an
 * event-loop server does. Round-robin load balancing. A request that would
 * wait more than `shedAfterMs` for the CPU is shed (503); a slow
 * dependency past 3 s is a 504, as on the platform.
 */
function runFleet(cfg) {
  const clock = new SimClock();
  const rand = mulberry32(SPIKY.seed);
  const modelRand = mulberry32(SPIKY.seed + 1);
  const { def } = apiDef();
  const cpuFreeAt = new Float64Array(cfg.containers);
  let rr = 0;
  const lat = [];
  const counts = { requests: 0, ok: 0, throttled: 0, error: 0, cold: 0 };
  let maxQueueMs = 0;
  arrivals(clock, SPIKY.phases, rand, (t) => {
    counts.requests++;
    const event = { productId: productId(1 + Math.floor(rand() * SPIKY.products)), slow: rand() < SPIKY.slowRate };
    const m = def.model(event, modelRand);
    const c = rr++ % cfg.containers;
    const start = Math.max(t, cpuFreeAt[c]);
    const wait = start - t;
    if (wait > maxQueueMs) maxQueueMs = wait;
    if (wait > SPIKY.fleet.shedAfterMs) {
      counts.error++;
      return;
    }
    cpuFreeAt[c] = start + m.cpuMs;
    const latency = wait + m.cpuMs + m.ioMs;
    if (latency > 3000) {
      counts.error++;
      return;
    }
    counts.ok++;
    lat.push(latency);
  });
  const endMs = (SPIKY.phases.at(-1)[1] + SPIKY.drainSec) * 1000;
  clock.run(endMs);
  const hours = endMs / 3_600_000;
  const hourly = SPIKY.fleet.vcpu * PRICES.containerVcpuHour + SPIKY.fleet.memoryGb * PRICES.containerGbHour;
  const cost = cfg.containers * hourly * hours + (PRICES.loadBalancerMonthly / 730) * hours;
  return summarise(cfg.name, lat, [], lat, counts, {
    throttleReasons: null, peakConcurrency: null, peakInstances: cfg.containers, instancesCreated: cfg.containers, scaledToZero: 0, resetAfterTimeout: 0,
    gbSeconds: null, provisionedGbSeconds: null, maxCpuQueueMs: r2(maxQueueMs), costUsd: r4(cost), costPerMillion: r2((cost / counts.requests) * 1e6),
  });
}

/** Part A: every configuration. */
export function runSpiky() {
  const results = SPIKY_CONFIGS.map((cfg, i) => (cfg.kind === 'fleet' ? runFleet(cfg) : runFaas(cfg, i === 0)));
  return { workload: { ...SPIKY }, results };
}

/** Part B workload. */
export const QUEUE = Object.freeze({
  seed: 7, perSec: 2000, durationSec: 60, drainSec: 120, partitions: 8, customers: 20_000, zipfS: 1.0, batchSize: 10,
  batchFailRate: 0.02, retryDelayMs: 200, visibilityTimeoutMs: 30_000, maxReceives: 5, memoryMb: 1769, hotShare: 0.25,
  batchIoMs: 20, recordCpuMs: 0.5,
});

/** Part B configurations. */
export const QUEUE_CONFIGS = Object.freeze([
  { name: 'unordered, 32 concurrent batches', ordered: false, lanes: 1, consumers: 32 },
  { name: 'ordered, 8 partitions x 1 lane', ordered: true, lanes: 1, consumers: 8 },
  { name: 'ordered, 8 partitions x 4 lanes', ordered: true, lanes: 4, consumers: 32 },
  { name: 'ordered 8 x 4, consumers 8 -> 32 at 20 s', ordered: true, lanes: 4, consumers: 8, scaleTo: 32, scaleAtSec: 20 },
  { name: 'ordered 8 x 4, one customer is 25% of traffic', ordered: true, lanes: 4, consumers: 32, hot: true },
]);

/** One queue configuration of part B. */
function runQueueConfig(cfg) {
  const clock = new SimClock();
  const q = QUEUE;
  const platform = new Platform({ clock, rand: mulberry32(q.seed + 1), accountLimit: 1000 });
  const failRand = mulberry32(q.seed + 2);
  const applied = new Map(); // key -> highest seq applied
  const finalSeq = new Map(); // key -> seq of the value left in the store (last write wins)
  let inversions = 0;
  let duplicates = 0;
  let applies = 0;
  platform.register({
    name: 'apply-events', memoryMb: q.memoryMb, timeoutMs: 10_000, initMs: (r) => 180 + r() * 160,
    model: (e) => ({ cpuMs: 1 + q.recordCpuMs * e.Records.length, ioMs: q.batchIoMs, memMb: 20 }),
    handler: (e) => {
      if (failRand() < q.batchFailRate) throw new Error('downstream blip');
      for (const r of e.Records) {
        applies++;
        const last = applied.get(r.key) ?? 0;
        if (r.seq < last) inversions++;
        else if (r.seq === last) duplicates++;
        if (r.seq > last) applied.set(r.key, r.seq);
        finalSeq.set(r.key, r.seq);
      }
      return { ok: true };
    },
  });
  const queue = new MessageQueue({ name: 'events', clock, partitions: q.partitions, ordered: cfg.ordered, lanesPerPartition: cfg.lanes, visibilityTimeoutMs: q.visibilityTimeoutMs, maxReceives: q.maxReceives });
  const esm = new EventSourceMapping({ queue, platform, functionName: 'apply-events', clock, rand: mulberry32(q.seed + 3), batchSize: q.batchSize, maxConcurrency: cfg.consumers, retryDelayMs: q.retryDelayMs }).start();
  let rebalance = null;
  if (cfg.scaleTo) clock.after(cfg.scaleAtSec * 1000, () => (rebalance = esm.setConcurrency(cfg.scaleTo)));
  const rand = mulberry32(q.seed);
  const pick = zipf(q.customers, q.zipfS);
  let maxDepth = 0;
  arrivals(clock, [[0, q.durationSec, q.perSec]], rand, () => {
    const key = cfg.hot && rand() < q.hotShare ? 'cust-hot' : `cust-${pick(rand())}`;
    queue.send(key, { amount: 1 });
    if (queue.depth > maxDepth) maxDepth = queue.depth;
  });
  clock.run((q.durationSec + q.drainSec) * 1000);
  let stale = 0;
  for (const [k, s] of finalSeq) if (s !== queue.keySeq.get(k)) stale++;
  const lanes = cfg.ordered ? queue.stats.perLane : [];
  const busiest = lanes.length ? Math.max(...lanes) : 0;
  const total = lanes.reduce((a, b) => a + b, 0);
  const st = queue.stats;
  const doneAt = queue.ages.length;
  const out = {
    config: cfg.name, sent: st.sent, deleted: st.deleted, catchUpSec: r2(Math.max(0, st.lastDeleteAt - q.durationSec * 1000) / 1000), p50AgeMs: r2(percentile(queue.ages, 50)),
    p99AgeMs: r2(percentile(queue.ages, 99)), maxAgeMs: r2(percentile(queue.ages, 100)), maxDepth, inversions, duplicates, staleKeys: stale,
    redeliveries: st.redeliveries, dlq: queue.dlq.size, batches: esm.stats.batches, failedBatches: esm.stats.failedBatches, concurrencyPeak: platform.stats('apply-events').peakConcurrency,
    busiestLanePct: total ? r2((100 * busiest) / total) : null, evenLanePct: lanes.length ? r2(100 / lanes.length) : null, applies, done: doneAt === st.sent - queue.dlq.size,
  };
  if (rebalance) out.rebalance = { from: cfg.consumers, to: cfg.scaleTo, lanesMoved: rebalance.moved, lanesPerConsumer: [Math.min(...rebalance.counts), Math.max(...rebalance.counts)] };
  platform.stop();
  queue.stop();
  return out;
}

/** Part B: every configuration. */
export function runQueue() {
  return { workload: { ...QUEUE }, results: QUEUE_CONFIGS.map(runQueueConfig) };
}

/** Both parts (the content of load_test.json). */
export function runAll() {
  return { spiky: runSpiky(), queue: runQueue() };
}
