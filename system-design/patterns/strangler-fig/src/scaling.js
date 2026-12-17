/**
 * Scaling the migration pipeline: how CDC is partitioned, what a hot key
 * does to it, how to change the number of partitions safely, and how a
 * percentage of users turns into a share of traffic.
 *
 * The facade itself scales by adding instances (it is stateless, see
 * facade.js); the parts that need partitioning are the data movers.
 * @module scaling
 *
 * @author Animesh Kumar Dubey
 */

import { VirtualScheduler, mulberry32 } from './clock.js';
import { BUCKETS, bucketOf, hash32, r2 } from './hash.js';
import { percentile } from './metrics.js';
import { ChangeLogStore } from './store.js';

/**
 * The legacy change stream of a busy shop, with one big customer (a
 * marketplace account) behind `hotShare` of all order changes.
 * @returns {{at: number, key: string, customer: string, version: number}[]}
 */
export function changeStream({ events = 20_000, ratePerSec = 2000, customers = 1000, ordersPerCustomer = 20, hotShare = 0.3, seed = 5 } = {}) {
  const rand = mulberry32(seed);
  const versions = new Map();
  const out = [];
  let t = 0;
  for (let i = 0; i < events; i++) {
    t += (-Math.log(1 - rand()) / ratePerSec) * 1000;
    const c = rand() < hotShare ? 0 : 1 + Math.floor(rand() * (customers - 1));
    const key = `o-${c}-${Math.floor(rand() * ordersPerCustomer)}`;
    const v = (versions.get(key) ?? 0) + 1;
    versions.set(key, v);
    out.push({ at: t, key, customer: `c-${c}`, version: v });
  }
  return out;
}

/**
 * Runs a change stream through partitioned CDC consumers on a virtual
 * clock. Each partition applies its events one at a time (applyMs each)
 * in arrival order; partitions run in parallel.
 * @param {object} o
 * @param {object[]} o.stream from changeStream
 * @param {number} o.partitions
 * @param {'order'|'customer'} [o.keyBy='order'] what the partitioner hashes
 * @param {number} [o.applyMs=1.5] per event
 * @param {{atMs: number, partitions: number, barrier: boolean}} [o.repartition] change the count mid-stream
 * @param {boolean} [o.guarded=true] apply with upsertIfNewer (false: blind writes)
 */
export async function runPartitionedCdc({ stream, partitions, keyBy = 'order', applyMs = 1.5, repartition = null, guarded = true }) {
  const timers = new VirtualScheduler(0);
  const target = new ChangeLogStore({ name: 'new', timers });
  let n = partitions;
  let paused = false;
  const queues = new Map();
  const busy = new Map();
  const perPartition = new Map();
  const lags = [];
  let reordered = 0;
  const latest = new Map();
  const partOf = (e) => hash32(keyBy === 'order' ? e.key : e.customer) % n;
  const applied = new Map();
  const pump = (p) => {
    if (busy.get(p)) return;
    const q = queues.get(p);
    if (!q || q.length === 0) return;
    busy.set(p, true);
    const e = q.shift();
    timers.setTimeout(() => {
      if ((applied.get(e.key) ?? 0) > e.version) reordered++;
      applied.set(e.key, Math.max(applied.get(e.key) ?? 0, e.version));
      if (guarded) target.upsertIfNewer('orders', e.key, { v: e.version }, e.version, 'cdc');
      else target.put('orders', e.key, { v: e.version }, { origin: 'cdc', sourceVersion: e.version });
      lags.push(timers.now() - e.at);
      busy.set(p, false);
      pump(p);
      if (paused && [...busy.values()].every((b) => !b)) drainedCheck();
    }, applyMs);
  };
  let drainedCheck = () => {};
  const enqueue = (e) => {
    const p = partOf(e);
    if (!queues.has(p)) queues.set(p, []);
    queues.get(p).push(e);
    perPartition.set(p, (perPartition.get(p) ?? 0) + 1);
    pump(p);
  };
  const pending = [];
  for (const e of stream) {
    latest.set(e.key, e.version);
    timers.setTimeout(() => (paused ? pending.push(e) : enqueue(e)), e.at);
  }
  let barrierMs = 0;
  if (repartition) {
    timers.setTimeout(() => {
      if (!repartition.barrier) {
        n = repartition.partitions; // events already queued stay where they are
        return;
      }
      // Barrier: stop taking new events, let every partition drain, then switch.
      paused = true;
      const t0 = timers.now();
      drainedCheck = () => {
        if ([...queues.values()].some((q) => q.length > 0) || [...busy.values()].some(Boolean)) return;
        drainedCheck = () => {};
        n = repartition.partitions;
        paused = false;
        barrierMs = timers.now() - t0;
        for (const e of pending.splice(0)) enqueue(e);
        for (const p of queues.keys()) pump(p);
      };
      for (const p of queues.keys()) pump(p);
      drainedCheck();
      // Partitions that were idle when the barrier began are already drained.
      timers.setTimeout(() => drainedCheck(), 0);
    }, repartition.atMs);
  }
  await timers.run();
  let wrongFinal = 0;
  for (const [k, v] of latest) if (target.peek('orders', k)?.value.v !== v) wrongFinal++;
  const busiest = Math.max(...perPartition.values());
  return {
    partitions,
    keyBy,
    events: stream.length,
    maxLagMs: Math.round(Math.max(...lags)),
    p99LagMs: Math.round(percentile(lags, 99)),
    busiestPartitionPct: r2((busiest / stream.length) * 100),
    reordered,
    wrongFinal,
    ...(repartition ? { barrierMs: Math.round(barrierMs) } : {}),
  };
}

/**
 * The share of requests that a canary percentage of users carries, when
 * user activity is skewed. 1% of users is not 1% of traffic.
 * @param {{user: number}[]} requests
 * @param {number} users
 * @param {number[]} percents
 * @param {string} [salt='orders:m1']
 */
export function trafficShareOfUsers(requests, users, percents, salt = 'orders:m1') {
  const per = new Array(users).fill(0);
  for (const r of requests) per[r.user]++;
  return percents.map((pct) => {
    let usersIn = 0;
    let reqIn = 0;
    for (let u = 0; u < users; u++) {
      if (bucketOf(`u${u}`, salt) < Math.round(pct * (BUCKETS / 100))) {
        usersIn++;
        reqIn += per[u];
      }
    }
    return { percent: pct, usersPct: r2((usersIn / users) * 100), requestsPct: r2((reqIn / requests.length) * 100) };
  });
}
