/**
 * The load simulation: a discrete-event run on a virtual clock that drives
 * the real pipeline (broker, workers, retry tiers, parking lot, DLQ,
 * breakers, downstream) with a modelled workload. Same seed, same numbers
 * on every machine; `make load-test` prints them and the regression test
 * compares them with tests/regression/golden/load_test.json.
 *
 * Workload: orders arrive as a Poisson process; each emits OrderCreated,
 * then OrderPaid 0.5 to 3 s later, then OrderShipped 1 to 5 s after that,
 * keyed by order id, from one of 8 warehouses. 0.5% of orders have an item
 * out of stock (a business rejection); 0.2% of downstream calls are slow
 * (3 s against a 1 s timeout; the effect still happens, so the retry is a
 * duplicate). Failures injected on top:
 *
 * - the downstream is down for 30 s (a full outage);
 * - a producer release sends 200 orders with a bad schema in 2 s (poison);
 * - warehouse w-3 is down for 120 s (a partial outage: 1 key in 8);
 * - in the storm runs: a bad deploy makes 40% of messages throw a TypeError
 *   for 60 s, then is rolled back.
 * @module simulation
 *
 * Author: Animesh Kumar Dubey
 */

import { mulberry32, SimClock } from './clock.js';
import { WAREHOUSES } from './messages.js';
import { percentile } from './metrics.js';
import { createPipeline, MAIN } from './pipeline.js';

/** The modelled workload (the README's "Load test" section quotes it). */
export const WORKLOAD = Object.freeze({
  ordersPerSec: 400 / 3,
  eventsPerOrder: 3,
  durationSec: 300,
  endSec: 1_200, // long enough for the 10 minute tier to drain
  partitions: 8,
  outOfStockRate: 0.005,
  slowRate: 0.002,
  timeoutMs: 1_000,
  downstream: Object.freeze({ baseMs: 3, meanExtraMs: 4, capMs: 60, capacityPerSec: 2_000, slowMs: 3_000 }),
  fullOutage: Object.freeze({ fromSec: 60, toSec: 90 }),
  poisonBurst: Object.freeze({ atSec: 120, orders: 200, overSec: 2 }),
  warehouseOutage: Object.freeze({ warehouse: 'w-3', fromSec: 150, toSec: 270 }),
  inPlace: Object.freeze({ maxAttempts: 4, baseMs: 200, capMs: 5_000, jitter: 'full' }),
  poisonRate: 0, // background poison (the storm example uses 0.2%)
  seed: 2026,
});

/** The storm runs: same traffic, no other failures, a bad deploy. */
export const STORM = Object.freeze({ badDeployFromSec: 150, rollbackSec: 210, failRate: 0.4, endSec: 600, dlqMaxEntries: 5_000 });

/** The pipeline configurations compared in the main table. */
export const CONFIGS = Object.freeze([
  { name: 'naive: retry everything in place', strategy: 'in-place', classifyErrors: false },
  { name: 'classified, transient retried in place', strategy: 'in-place' },
  { name: 'retry topics, no parking lot', strategy: 'retry-topics', parking: false },
  { name: 'retry topics + parking lot', strategy: 'retry-topics', parking: true },
  { name: 'retry topics + parking lot + downstream breaker', strategy: 'retry-topics', parking: true, downstreamBreaker: {} },
  { name: 'retry topics + parking lot, 4 partitions', strategy: 'retry-topics', parking: true, partitions: 4 },
]);

const r2 = (x) => Math.round(x * 100) / 100;
const r1 = (x) => Math.round(x * 10) / 10;

/**
 * One run.
 * @param {object} cfg pipeline options plus `name`
 * @param {object} [o]
 * @param {typeof WORKLOAD} [o.workload]
 * @param {{badDeployFromSec: number, rollbackSec: number, failRate: number}|null} [o.badDeploy]
 * @param {boolean} [o.failures] inject the outage, poison burst and warehouse outage
 * @param {number} [o.endSec]
 * @param {(t: number, p: object) => void} [o.sample] called every second
 * @returns {object} the row
 */
export function runSim(cfg, { workload = WORKLOAD, badDeploy = null, failures = true, endSec = workload.endSec, sample = null } = {}) {
  const w = workload;
  const clock = new SimClock();
  const arrivals = mulberry32(w.seed);
  const latencies = [];
  let lastTerminal = 0;
  const outcomes = { done: 0, rejected: 0, dlq: 0 };
  const { name, partitions = w.partitions, ...options } = cfg;
  const p = createPipeline({
    clock, rand: mulberry32(w.seed + 1), partitions, timeoutMs: w.timeoutMs, inPlace: w.inPlace,
    downstreamOptions: { ...w.downstream, slowRate: w.slowRate },
    ...options,
    onTerminal: (rec, outcome) => {
      outcomes[outcome]++;
      lastTerminal = clock.now();
      if (outcome === 'done') latencies.push(clock.now() - rec.headers['published-at']);
    },
  }).start();

  // Arrivals: orders until durationSec, each with its three events.
  let orders = 0;
  const end = w.durationSec * 1000;
  const emit = (orderId, warehouse, oos, poison) => {
    const items = [poison ? { sku: 'sku-7', qty: 2 } : { sku: oos ? 'sku-oos' : `sku-${1 + Math.floor(arrivals() * 50)}`, quantity: 1 + Math.floor(arrivals() * 3) }];
    p.publish({ orderId, type: 'OrderCreated', seq: 1, warehouse, items }, { producer: poison ? 'order-service v1.8 (bad build)' : 'order-service' });
    const paidAfter = 500 + arrivals() * 2500;
    const shippedAfter = paidAfter + 1000 + arrivals() * 4000;
    clock.after(paidAfter, () => p.publish({ orderId, type: 'OrderPaid', seq: 2, warehouse, amountCents: 1999 }));
    clock.after(shippedAfter, () => p.publish({ orderId, type: 'OrderShipped', seq: 3, warehouse }));
  };
  const nextOrder = () => {
    if (clock.now() >= end) return;
    orders++;
    const id = `ord-${orders.toString(36)}`;
    const warehouse = WAREHOUSES[Math.floor(arrivals() * WAREHOUSES.length)];
    const oos = arrivals() < w.outOfStockRate;
    emit(id, warehouse, oos, w.poisonRate > 0 && arrivals() < w.poisonRate);
    clock.after((-Math.log(1 - arrivals()) * 1000) / w.ordersPerSec, nextOrder);
  };
  clock.after(0, nextOrder);

  if (failures) {
    const fo = w.fullOutage;
    clock.after(fo.fromSec * 1000, () => p.downstream.setDown(true));
    clock.after(fo.toSec * 1000, () => p.downstream.setDown(false));
    const pb = w.poisonBurst;
    for (let i = 0; i < pb.orders; i++) {
      clock.after(pb.atSec * 1000 + (i * pb.overSec * 1000) / pb.orders, () => {
        orders++;
        emit(`ord-${orders.toString(36)}`, WAREHOUSES[i % WAREHOUSES.length], false, true);
      });
    }
    const wo = w.warehouseOutage;
    clock.after(wo.fromSec * 1000, () => p.downstream.setWarehouseDown(wo.warehouse, true));
    clock.after(wo.toSec * 1000, () => p.downstream.setWarehouseDown(wo.warehouse, false));
  }
  if (badDeploy) {
    clock.after(badDeploy.badDeployFromSec * 1000, () => p.setBug(badDeploy.failRate));
    clock.after(badDeploy.rollbackSec * 1000, () => p.setBug(null));
  }

  // Sample lag and the parking lot every second.
  let maxLag = 0;
  let maxLagAt = 0;
  let pausedSec = 0;
  const tick = () => {
    const lag = p.groups.main.lag();
    if (lag > maxLag) {
      maxLag = lag;
      maxLagAt = clock.now() / 1000;
    }
    if (p.breakers.some((b) => b.state !== 'closed')) pausedSec++;
    sample?.(clock.now() / 1000, p);
    if (clock.now() < endSec * 1000) clock.after(1000, tick);
  };
  clock.after(1000, tick);
  clock.run(endSec * 1000);

  const ds = p.downstream.stats;
  const published = p.stats.published;
  const row = {
    config: name,
    messages: published,
    donePct: r2((100 * outcomes.done) / published),
    rejected: outcomes.rejected,
    dlq: p.dlq.stats.added,
    dlqEvicted: p.dlq.stats.evicted,
    parkedAtEnd: p.parkedNow,
    notFinished: published - outcomes.done - outcomes.rejected - outcomes.dlq - p.parkedNow,
    p50Ms: r1(percentile(latencies, 50)),
    p95Ms: r1(percentile(latencies, 95)),
    p99Ms: r1(percentile(latencies, 99)),
    maxLag,
    maxLagAtSec: maxLagAt,
    drainSec: r1(Math.max(0, lastTerminal / 1000 - w.durationSec)),
    callsPerMessage: r2(ds.calls / published),
    retries: { ...p.stats.retried, inPlace: p.stats.inPlaceRetries },
    outOfOrder: ds.outOfOrder,
    wrongFinalStatus: p.downstream.wrongFinalStatus(),
    duplicatesAbsorbed: ds.duplicates,
    overloaded503: ds.overloaded,
    maxParked: p.stats.maxParked,
    maxHeldKeys: p.stats.maxHeldKeys,
    breakerOpens: Object.fromEntries(p.breakers.map((b) => [b.name, b.stats.opened])),
    pausedSec,
  };
  return { row, pipeline: p, clock };
}

/** The storm pair: same traffic, a bad deploy, with and without the storm breaker. */
export function runStorm({ workload = WORKLOAD, storm = STORM } = {}) {
  const base = { strategy: 'retry-topics', parking: true, downstreamBreaker: {}, dlq: { maxEntries: storm.dlqMaxEntries } };
  const rows = [];
  for (const [name, stormOpts] of [
    ['bad deploy, alert only', { pause: false }],
    ['bad deploy, alert + storm breaker', { pause: true, cooldownMs: 20_000 }],
  ]) {
    const timeline = [];
    const { row, pipeline } = runSim({ name, ...base, storm: stormOpts }, {
      workload, badDeploy: storm, failures: false, endSec: storm.endSec,
      sample: (t, p) => {
        if (t >= storm.badDeployFromSec - 10 && t <= storm.rollbackSec + 60 && t % 5 === 0) {
          timeline.push({ t, dlqDepth: p.dlq.depth, mainLag: p.groups.main.lag(), storm: p.storm?.state ?? 'none' });
        }
      },
    });
    const firstAlert = pipeline.alerts[0];
    rows.push({
      ...row,
      alertAfterSec: firstAlert ? r1(firstAlert.at / 1000 - storm.badDeployFromSec) : null,
      alertDlqRatio: firstAlert?.dlqRatio ?? null,
      stormTransitions: (pipeline.storm?.transitions ?? []).map((x) => ({ atSec: r1(x.at / 1000), to: x.to, ratio: x.ratio })),
      timeline,
      dlqBySummary: pipeline.dlq.summary().slice(0, 3).map(({ kind, class: cls, stackHash, count, keys }) => ({ kind, class: cls, stackHash, count, keys })),
    });
  }
  return { storm: { ...storm }, rows };
}

/** Every configuration and the storm pair (the golden file load_test.json). */
export function runAll() {
  const results = CONFIGS.map((cfg) => runSim(cfg).row);
  return { workload: JSON.parse(JSON.stringify(WORKLOAD)), results, storm: runStorm() };
}

export { MAIN };
