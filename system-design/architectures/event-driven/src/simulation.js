/**
 * The load simulation, on a virtual clock (`SimClock`). It drives the real
 * bus, consumers, services and projections with a modelled workload:
 *
 * - 5,000 orders a minute for 3 minutes (Poisson arrivals), restaurants
 *   Zipf-distributed, four cities, 1 to 4 items;
 * - every service costs time per event it acts on (payment 30 ms for the
 *   card network, dispatch 6 ms, ...), every fetch waits 5 ms for more data
 *   and every batch pays 2 ms for fetch and commit;
 * - 0.5% of publishes are written twice (a producer retry after a lost
 *   acknowledgement) and 1 order in 2,000 comes from a legacy writer that
 *   bypasses the registry with `items: null` (a poison event).
 *
 * Eight configurations change one thing each (partitions, a consumer that
 * crashes and catches up, thin events with the order API down, orchestration,
 * a schema rollout, a breaking change without a registry). After the 3
 * minutes the clock runs 2 more minutes to drain the backlog.
 *
 * `replayHour` rebuilds the analytics projection from an hour of events
 * (300,000 orders, about 1.8 million events) with 1, 4 and 16 partitions,
 * and with a skewed key.
 * @module simulation
 *
 * @author Animesh Kumar Dubey
 */

import { isDeepStrictEqual } from 'node:util';
import { partitionFor } from './bus.js';
import { mulberry32, SimClock } from './clock.js';
import { CITIES, CURRENCY_OF, round2, TERMINAL } from './events.js';
import { percentile } from './metrics.js';
import { AnalyticsProjection } from './projections.js';
import { catalogueRegistry, catalogueUpcasters, EventReader } from './schema.js';
import { createSystem, READS, SIM_COSTS } from './system.js';

/** The modelled workload. */
export const WORKLOAD = Object.freeze({
  ordersPerMin: 5000, durationSec: 180, drainSec: 120, restaurants: 500, restaurantZipf: 1.1, customers: 100_000,
  poisonEvery: 2000, producerDuplicateRate: 0.005, readAfterMs: 50, seed: 42,
});

/** Platform settings shared by every configuration. */
export const PLATFORM = Object.freeze({
  partitions: 8, callbackMs: 8, fetchWaitMs: 5, batchOverheadMs: 2, maxBatch: 50, sessionTimeoutMs: 10_000,
  retry: { baseMs: 50, capMs: 2000, maxAttempts: 3 }, costs: SIM_COSTS,
});

const r2 = (x) => Math.round(x * 100) / 100;

/**
 * Zipf sampler over 1..n: P(k) proportional to 1 / k^s.
 * @returns {(u: number) => number}
 */
export function zipf(n, s) {
  const cdf = new Float64Array(n);
  let sum = 0;
  for (let k = 1; k <= n; k++) {
    sum += 1 / k ** s;
    cdf[k - 1] = sum;
  }
  for (let i = 0; i < n; i++) cdf[i] /= sum;
  return (u) => {
    let lo = 0;
    let hi = n - 1;
    while (lo < hi) {
      const mid = (lo + hi) >> 1;
      if (cdf[mid] < u) lo = mid + 1;
      else hi = mid;
    }
    return lo + 1;
  };
}

/**
 * A deterministic stream of order requests.
 * @param {number} seed
 * @returns {() => object} the next order's input
 */
export function orderStream(seed = WORKLOAD.seed) {
  const rand = mulberry32(seed);
  const restaurant = zipf(WORKLOAD.restaurants, WORKLOAD.restaurantZipf);
  return () => {
    const u = rand();
    let acc = 0;
    let city = CITIES[CITIES.length - 1].city;
    for (const c of CITIES) {
      acc += c.share;
      if (u < acc) {
        city = c.city;
        break;
      }
    }
    const n = 1 + Math.floor(rand() * 4);
    const items = Array.from({ length: n }, (_, i) => ({ sku: `sku-${i + 1 + Math.floor(rand() * 40)}`, qty: 1 + Math.floor(rand() * 3), price: 4.5 + Math.floor(rand() * 41) / 2 }));
    return { customerId: `c-${Math.floor(rand() * WORKLOAD.customers)}`, restaurantId: `r-${restaurant(rand())}`, city, items };
  };
}

/** The configurations of the load test. */
export const CONFIGS = [
  { name: 'baseline: state events, choreography, 8 partitions' },
  { name: '2 partitions (payment cannot keep up)', partitions: 2 },
  {
    name: 'analytics crashes at 60 s, back at 120 s', series: 'analytics',
    faults: (sys, at) => {
      at(60_000, () => sys.consumers.analytics[0].crash({ afterEffects: true }));
      at(120_000, () => sys.consumers.analytics[0].restart());
    },
    catchUp: { group: 'analytics', fromMs: 120_000 },
  },
  {
    name: 'thin events, order API down 60-90 s', style: 'notification',
    faults: (sys, at) => {
      at(60_000, () => { sys.services.order.readApiDown = true; });
      at(90_000, () => { sys.services.order.readApiDown = false; });
    },
  },
  {
    name: 'state events, order API down 60-90 s',
    faults: (sys, at) => {
      at(60_000, () => { sys.services.order.readApiDown = true; });
      at(90_000, () => { sys.services.order.readApiDown = false; });
    },
  },
  { name: 'orchestration (state events)', flow: 'orchestration', instances: { orchestrator: 2 } },
  {
    name: 'schema v3 rollout at 90 s, registry + upcaster',
    faults: (sys, at) => at(90_000, () => { sys.services.order.writeVersion = 3; }),
  },
  {
    name: 'breaking v3 at 90 s, no registry', validateAtProducer: false,
    faults: (sys, at) => at(90_000, () => {
      sys.services.order.writeVersion = 3;
      sys.services.order.breaking = true;
    }),
  },
];

/**
 * Runs one configuration.
 * @param {object} config one of CONFIGS (or your own)
 * @param {object} [w] workload overrides (tests use a shorter run)
 */
export function runConfig(config, w = {}) {
  const W = { ...WORKLOAD, ...w };
  const clock = new SimClock();
  const lag = [];
  const flow = [];
  const placedLag = [];
  let doneInTime = 0;
  const endMs = W.durationSec * 1000;
  const sys = createSystem({
    clock, seed: W.seed, style: config.style ?? 'state', flow: config.flow ?? 'choreography', partitions: config.partitions ?? PLATFORM.partitions,
    instances: config.instances ?? {}, costs: PLATFORM.costs, callbackMs: PLATFORM.callbackMs, fetchWaitMs: PLATFORM.fetchWaitMs,
    batchOverheadMs: PLATFORM.batchOverheadMs, maxBatch: PLATFORM.maxBatch, retry: PLATFORM.retry, sessionTimeoutMs: PLATFORM.sessionTimeoutMs,
    producerDuplicateRate: W.producerDuplicateRate, validateAtProducer: config.validateAtProducer ?? true,
    onViewApplied: (e, lagMs, flowMs) => {
      lag.push(lagMs);
      if (e.type === 'OrderPlaced') placedLag.push(lagMs);
      if (flowMs !== null) {
        flow.push(flowMs);
        if (clock.now() <= endMs) doneInTime++;
      }
    },
  }).start();
  const at = (ms, fn) => clock.after(ms - clock.now(), fn);
  config.faults?.(sys, at);

  // Arrivals.
  const rand = mulberry32(W.seed + 1);
  const next = orderStream(W.seed + 2);
  const ratePerMs = W.ordersPerMin / 60_000;
  let placed = 0;
  const arrive = () => {
    if (clock.now() >= endMs) return;
    placed++;
    sys.place(next(), { poison: placed % W.poisonEvery === 0 });
    clock.after(-Math.log(1 - rand()) / ratePerMs, arrive);
  };
  clock.after(-Math.log(1 - rand()) / ratePerMs, arrive);

  // Lag, sampled every second.
  const maxLag = {};
  const series = [];
  let catchUpMs = null;
  const sample = () => {
    const lags = sys.lags();
    for (const [g, v] of Object.entries(lags)) maxLag[g] = Math.max(maxLag[g] ?? 0, v);
    const t = clock.now();
    if (config.series && t % 5000 === 0) series.push({ t: t / 1000, lag: lags[config.series] });
    if (config.catchUp && catchUpMs === null && t > config.catchUp.fromMs && lags[config.catchUp.group] <= 100) catchUpMs = t - config.catchUp.fromMs;
    if (t < endMs + W.drainSec * 1000) clock.after(1000, sample);
  };
  clock.after(1000, sample);
  clock.run(endMs + W.drainSec * 1000);

  let terminal = 0;
  for (const o of sys.view.orders.values()) if (TERMINAL.has(o.status)) terminal++;
  const pub = sys.published();
  const dupWrites = Object.values(sys.producers).reduce((a, p) => a + p.stats.duplicates, 0);
  const worst = Object.entries(maxLag).sort((a, b) => b[1] - a[1])[0];
  const readers = Object.values(sys.readers);
  const out = {
    config: config.name, orders: placed, completed: terminal, stuckOrders: placed - terminal,
    eventsPerOrder: r2((pub.events - dupWrites) / placed), messagesPerOrder: r2((pub.events + pub.commands - dupWrites) / placed),
    bytesPerEvent: Math.round(pub.bytes / (pub.events + pub.commands)),
    p50Ms: r2(percentile(flow, 50)), p95Ms: r2(percentile(flow, 95)), p99Ms: r2(percentile(flow, 99)),
    viewLagP50Ms: r2(percentile(lag, 50)), viewLagP99Ms: r2(percentile(lag, 99)),
    readAfterWriteMissPct: r2((100 * placedLag.filter((x) => x > W.readAfterMs).length) / Math.max(1, placedLag.length)),
    maxLagEvents: worst[1], maxLagGroup: worst[0], lagAtEnd: Object.values(sys.lags()).reduce((a, b) => a + b, 0),
    duplicatesAbsorbed: sys.duplicatesAbsorbed(), producerDuplicates: dupWrites, dlq: sys.dlqCount(),
    callbacksPerOrder: r2(sys.callbacksMade() / placed), orderApiFailures: sys.services.order.stats.apiFailures,
    viewParked: sys.view.stats.parked, kitchenParked: sys.services.kitchen.stats.parked,
    upcasts: readers.reduce((a, r) => a + r.stats.upcast, 0), forwardReads: readers.reduce((a, r) => a + r.stats.forward, 0),
    // Throughput while orders arrive: what only finishes in the drain time does not count.
    completedPerSec: r2(doneInTime / W.durationSec), errorPct: r2((100 * (placed - terminal)) / placed),
  };
  if (config.catchUp) out.catchUpSec = catchUpMs === null ? null : catchUpMs / 1000;
  if (config.series) out.series = series;
  if (config.catchUp) out.rebalances = sys.groups[config.catchUp.group].stats.rebalances;
  return out;
}

// ---------------------------------------------------------------------------
// Replay of one hour
// ---------------------------------------------------------------------------
export const REPLAY = Object.freeze({ minutes: 60, v1Minutes: 20, applyMs: 0.05, fetchMs: 5, batch: 500, declinedPermille: 20 });

const STEPS_OK = ['OrderPlaced', 'PaymentAuthorized', 'OrderAccepted', 'FoodReady', 'CourierAssigned', 'OrderDelivered'];
const STEPS_DECLINED = ['OrderPlaced', 'PaymentFailed', 'OrderCancelled'];

/** The orders of the replayed hour (generated once, then re-partitioned per configuration). */
function hourOfOrders() {
  const next = orderStream(WORKLOAD.seed + 7);
  const rand = mulberry32(WORKLOAD.seed + 8);
  const n = WORKLOAD.ordersPerMin * REPLAY.minutes;
  const v1Until = WORKLOAD.ordersPerMin * REPLAY.v1Minutes;
  const orders = new Array(n);
  for (let i = 0; i < n; i++) {
    const input = next();
    const total = round2(input.items.reduce((s, it) => s + it.qty * it.price, 0));
    orders[i] = {
      orderId: `ord-${(i + 1).toString(36).padStart(6, '0')}`, customerId: input.customerId, restaurantId: input.restaurantId, city: input.city,
      items: input.items, total, version: i < v1Until ? 1 : 2, declined: rand() * 1000 < REPLAY.declinedPermille,
    };
  }
  return orders;
}

/** The event for step `s` of order `o`, as the log holds it. */
function eventOf(o, s) {
  const steps = o.declined ? STEPS_DECLINED : STEPS_OK;
  const type = steps[s];
  if (type !== 'OrderPlaced') return { id: `${o.orderId}-${s}`, type, version: 1, key: o.orderId, orderVersion: s + 1, data: { orderId: o.orderId } };
  const data = { orderId: o.orderId, customerId: o.customerId, restaurantId: o.restaurantId, city: o.city, items: o.items, total: o.total };
  if (o.version >= 2) Object.assign(data, { currency: CURRENCY_OF[o.city], promoCode: null });
  return { id: `${o.orderId}-0`, type, version: o.version, key: o.orderId, orderVersion: 1, data };
}

/**
 * Rebuilds the analytics projection from the hour's log with one consumer
 * per partition, on a virtual clock: each batch of 500 events costs one
 * fetch (5 ms) plus 0.05 ms per event (writes batched to the store).
 * @param {Array<{partitions: number, keyBy: 'order'|'restaurant'}>} [configs]
 */
export function replayHour(configs = [{ partitions: 1, keyBy: 'order' }, { partitions: 4, keyBy: 'order' }, { partitions: 16, keyBy: 'order' }, { partitions: 16, keyBy: 'restaurant' }]) {
  const orders = hourOfOrders();
  const registry = catalogueRegistry('state');
  const results = [];
  let reference = null;
  for (const c of configs) {
    // Partition the log: every event of an order goes where its key hashes.
    const sizes = new Int32Array(c.partitions);
    const pOf = new Int32Array(orders.length);
    let events = 0;
    orders.forEach((o, i) => {
      const p = partitionFor(c.keyBy === 'order' ? o.orderId : o.restaurantId, c.partitions);
      pOf[i] = p;
      const n = o.declined ? 3 : 6;
      sizes[p] += n;
      events += n;
    });
    const logs = Array.from({ length: c.partitions }, (_, p) => new Int32Array(sizes[p]));
    const fill = new Int32Array(c.partitions);
    orders.forEach((o, i) => {
      const p = pOf[i];
      const n = o.declined ? 3 : 6;
      for (let s = 0; s < n; s++) logs[p][fill[p]++] = i * 8 + s;
    });
    const reader = new EventReader({ registry, upcasters: catalogueUpcasters(), reads: READS.analytics });
    const projection = new AnalyticsProjection({ details: (e) => reader.read(e) });
    const clock = new SimClock();
    let done = 0;
    let lastMs = 0;
    for (let p = 0; p < c.partitions; p++) {
      let pos = 0;
      const step = () => {
        const end = Math.min(pos + REPLAY.batch, logs[p].length);
        for (; pos < end; pos++) {
          const ref = logs[p][pos];
          projection.apply(eventOf(orders[ref >> 3], ref & 7));
        }
        if (pos < logs[p].length) clock.after(REPLAY.fetchMs + REPLAY.batch * REPLAY.applyMs, step);
        else {
          done++;
          lastMs = Math.max(lastMs, clock.now());
        }
      };
      if (logs[p].length) clock.after(REPLAY.fetchMs + Math.min(REPLAY.batch, logs[p].length) * REPLAY.applyMs, step);
    }
    clock.run();
    const snapshot = projection.snapshot();
    if (!reference) reference = snapshot;
    const busiest = Math.max(...sizes);
    results.push({
      config: `${c.partitions} partition${c.partitions > 1 ? 's' : ''}, keyed by ${c.keyBy}`, partitions: c.partitions, keyBy: c.keyBy, events,
      rebuildSec: r2(lastMs / 1000), eventsPerSec: Math.round(events / (lastMs / 1000)),
      busiestPartitionPct: r2((100 * busiest) / events), evenSharePct: r2(100 / c.partitions),
      sameResult: isDeepStrictEqual(snapshot, reference), upcastV1: reader.stats.upcast,
    });
  }
  return {
    orders: orders.length, minutes: REPLAY.minutes, v1Minutes: REPLAY.v1Minutes, applyMs: REPLAY.applyMs, fetchMs: REPLAY.fetchMs, batch: REPLAY.batch,
    totals: { orders: reference.orders, delivered: reference.delivered, cancelled: reference.cancelled, valueCents: reference.valueCents },
    results,
  };
}

/** Every configuration plus the replay: what `make load-test` prints and load_test.json holds. */
export function runAll(w = {}) {
  return {
    workload: { ...WORKLOAD, ...w },
    platform: { ...PLATFORM, costs: { ...PLATFORM.costs } },
    results: CONFIGS.map((c) => runConfig(c, w)),
    replay: replayHour(),
  };
}
