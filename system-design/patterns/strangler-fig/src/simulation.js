/**
 * Deterministic simulation of a staged rollout on a virtual clock
 * (`make load-test`, pinned by tests/regression/golden/load_test.json).
 *
 * It drives the REAL code: the facade (rules, sticky buckets, read-your-
 * writes tokens, fallbacks, metrics), the shadower and diff engine, the
 * monolith and the new services with their stores, the CDC replicator, the
 * burn-rate monitor and the rollout controller. What it models is only
 * what one process cannot have: network and server latency, and faults.
 *
 * Twenty minutes of traffic at 20 requests a second (24,000 requests;
 * 55% GET /orders/:id, 25% GET /customers/:id, 12% POST /orders, 8% PUT
 * /customers/:id) from 5,000 users with Zipf activity. The two read routes
 * roll out 1% -> 10% -> 50% -> 100%, 5 minutes per stage; writes stay on
 * legacy (they move later, at cutover). 10% of reads that legacy serves are
 * shadowed. Then three things go wrong, at the same moments in every
 * configuration:
 *
 *   6:30   orders-svc v2 is deployed: it answers 500 for every EUR order
 *   12:00  the CDC consumer crashes; it restarts at 12:30 from its checkpoint
 *   16:30  (no-guard only) on-call rolls back by hand
 *
 * Latency and faults are drawn from a hash of the request id, so every
 * configuration sees the same requests with the same luck:
 *
 *   no-guard      stages on a timer, a human rolls back 10 minutes later
 *   burn-rate     automatic rollback on the multiwindow burn-rate rule
 *   shadow-gate   v2 goes to shadow first (2-minute soak, 50% mirrored);
 *                 promoted only at 1% mismatches and errors or less, over
 *                 at least 100 mirrored answers, so users never see it
 *   shadow-sync   shadow-gate with the mirror awaited before answering (the
 *                 bug that puts shadowing on the critical path)
 * @module simulation
 *
 * @author Animesh Kumar Dubey
 */

import { VirtualScheduler, mulberry32 } from './clock.js';
import { hash32, r2, zipf } from './hash.js';
import { buildWorld, migrate } from './index.js';
import { Registry, percentile } from './metrics.js';
import { driftKeys } from './migration.js';
import { facadeMetrics } from './observability.js';
import { BurnRateMonitor, RolloutController, shadowGate } from './rollout.js';
import { RuleStore, makeRules } from './rules.js';
import { OrdersService } from './services.js';
import { Shadower } from './shadow.js';
import { Facade } from './facade.js';
import { LocalBackend } from './transport.js';

export const WORKLOAD = Object.freeze({
  seed: 42,
  durationSec: 1200,
  requestsPerSec: 20,
  users: 5000,
  userZipfS: 0.8,
  mix: { orders_get: 0.55, customers_get: 0.25, orders_create: 0.12, customers_update: 0.08 },
  stages: [1, 10, 50, 100],
  stageSec: 300,
  shadowPercent: 10,
  bugAtSec: 390,
  cdcCrashAtSec: 720,
  cdcRestartAtSec: 750,
  manualRollbackAfterSec: 600,
  soakSec: 120,
  soakShadowPercent: 50,
  maxMismatch: 0.01,
  minCompared: 100,
  slo: 0.999,
  burnRateThreshold: 14.4,
  windowsSec: { long: 300, short: 25 },
  // Latency models in ms: base + exponential tail; slowShare of calls add slowMs more.
  latency: {
    legacy: { baseMs: 18, tailMs: 6, slowShare: 0.01, slowMs: 120, failRate: 0.0002 },
    new: { baseMs: 7, tailMs: 3, slowShare: 0.002, slowMs: 60, failRate: 0.0002 },
    facade: { baseMs: 0.25, tailMs: 0.12, pauseShare: 0.01, pauseMs: 8 },
  },
  cdc: { pollMs: 250, applyMs: 0.2, checkpointEvery: 50 },
});

export const CONFIGS = Object.freeze([
  { name: 'no-guard', autoRollback: false, shadowGate: false, shadowSync: false },
  { name: 'burn-rate', autoRollback: true, shadowGate: false, shadowSync: false },
  { name: 'shadow-gate', autoRollback: true, shadowGate: true, shadowSync: false },
  { name: 'shadow-sync', autoRollback: true, shadowGate: true, shadowSync: true },
]);

/** A uniform number in [0, 1) from a string: the same for every configuration. */
const u01 = (s) => hash32(s) / 4294967296;

/** Latency of one call: base + exponential tail (+ a slow call now and then). */
function draw(model, key) {
  const a = u01(`${key}:a`);
  const b = u01(`${key}:b`);
  let ms = model.baseMs + -Math.log(1 - a) * model.tailMs;
  if (model.slowShare && b < model.slowShare) ms += model.slowMs * (0.5 + u01(`${key}:c`));
  if (model.pauseShare && b < model.pauseShare) ms += model.pauseMs * (0.5 + u01(`${key}:c`));
  return ms;
}

/** The request sequence (the same for every configuration). */
export function makeRequests(w = WORKLOAD) {
  const rand = mulberry32(w.seed);
  const pickUser = zipf(w.users, w.userZipfS, rand);
  const out = [];
  let t = 0;
  let n = 0;
  const end = w.durationSec * 1000;
  for (;;) {
    t += (-Math.log(1 - rand()) / w.requestsPerSec) * 1000;
    if (t >= end) break;
    const u = rand();
    let acc = 0;
    let route = 'orders_get';
    for (const [r, share] of Object.entries(w.mix)) {
      acc += share;
      if (u < acc) {
        route = r;
        break;
      }
    }
    out.push({ at: t, id: `r${++n}`, user: pickUser(), route, pick: rand(), lines: 1 + Math.floor(rand() * 3), price: 500 + Math.floor(rand() * 9000) });
  }
  return out;
}

/**
 * Runs one configuration.
 * @param {object} config one of CONFIGS
 * @param {object[]} requests from makeRequests
 * @param {object} [w]
 */
export async function runConfig(config, requests, w = WORKLOAD) {
  const timers = new VirtualScheduler(0);
  const world = buildWorld({ timers, seed: { customers: 400, orders: 2000 } });
  await migrate(world, timers);
  const cdc = world.cdc;
  Object.assign(cdc, { pollMs: w.cdc.pollMs, applyMs: w.cdc.applyMs, checkpointEvery: w.cdc.checkpointEvery });

  // Users: each acts for one customer of the shop (skewed: big customers have many users).
  const custKeys = world.legacy.keys('CUST_MST');
  const users = Array.from({ length: w.users }, (_, i) => {
    const c = custKeys[Math.floor(custKeys.length * u01(`user${i}`) ** 2)];
    const row = world.legacy.get('CUST_MST', c).value;
    return { id: `u${i}`, customerId: `c-${c}`, tenant: row.TENANT_CD.toLowerCase(), minLsn: 0 };
  });
  const ordersOf = new Map();
  for (const k of world.legacy.keys('ORD_HDR')) {
    const c = `c-${world.legacy.get('ORD_HDR', k).value.CUST_NO}`;
    if (!ordersOf.has(c)) ordersOf.set(c, []);
    ordersOf.get(c).push(`o-${k}`);
  }
  const allOrders = world.legacy.keys('ORD_HDR').map((k) => `o-${k}`);
  const currencyOf = new Map(users.map((u) => [u.tenant, ['globex', 'hooli', 'tyrell'].includes(u.tenant) ? 'EUR' : 'USD']));

  const lat = (model, name) => (req) => draw(model, `${req.headers['x-request-id']}:${name}${req.headers['x-shadow'] ? ':shadow' : ''}`);
  const fault = (model, name) => (req) => (u01(`${req.headers['x-request-id']}:${name}:fault`) < model.failRate ? 'unavailable' : null);
  const legacy = new LocalBackend({ app: world.legacyApp, timers, latency: lat(w.latency.legacy, 'legacy'), fault: fault(w.latency.legacy, 'legacy') });
  const mk = (app, name) => new LocalBackend({ app, timers, latency: lat(w.latency.new, name), fault: fault(w.latency.new, name) });
  const v2 = new OrdersService({ store: world.newStore, timers, effects: world.legacyApp.effects, bugs: { eurCrash: true }, version: 'v2' });
  const backends = { legacy, new: { orders: mk(world.orders, 'orders'), customers: mk(world.customers, 'customers') }, candidate: { orders: mk(v2, 'orders-v2'), customers: mk(world.customers, 'customers') } };

  const registry = new Registry();
  const metrics = facadeMetrics(registry);
  const rules = new RuleStore(makeRules({ routes: { orders_get: { shadowPercent: w.shadowPercent }, customers_get: { shadowPercent: w.shadowPercent } } }), timers);
  const shadower = new Shadower({ backendFor: (target, group) => backends[target][group], timers, metrics, maxInFlight: 64 });
  const facade = new Facade({
    rules, backends, timers, metrics, shadower, shadowSync: config.shadowSync,
    appliedLsn: () => world.newStore.checkpoint('cdc'),
    overhead: (req) => draw(w.latency.facade, `${req.headers['x-request-id']}:facade`),
    newId: () => 'none',
  });
  const monitor = new BurnRateMonitor({ timers, routes: ['orders_get', 'customers_get'], slo: w.slo, longMs: w.windowsSec.long * 1000, shortMs: w.windowsSec.short * 1000 });
  facade.observe((e) => monitor.record(e));
  const ctl = (scope, routesWatched) => {
    const m = new BurnRateMonitor({ timers, routes: routesWatched, slo: w.slo, longMs: w.windowsSec.long * 1000, shortMs: w.windowsSec.short * 1000 });
    facade.observe((e) => m.record(e));
    return new RolloutController({ rules, scope, timers, monitor: m, stages: w.stages, stageMs: w.stageSec * 1000, autoRollback: config.autoRollback, burnRateThreshold: w.burnRateThreshold, metrics });
  };
  const orders = ctl('orders_get', ['orders_get']);
  const customers = ctl('customers_get', ['customers_get']);

  // Measurements.
  const rows = [];
  const drift = [];
  const lagMs = [];
  const events = [];
  let candidate = null;
  const sampler = () => {
    let d = 0;
    for (const t of ['ORD_HDR', 'CUST_MST']) d += driftKeys({ source: world.legacy, target: world.newStore, table: t });
    drift.push(d);
    lagMs.push(cdc.lagMs());
    if (timers.now() < w.durationSec * 1000) timers.setTimeout(sampler, 2000);
  };

  // The script.
  timers.setTimeout(() => {
    cdc.start();
    orders.start();
    customers.start();
    sampler();
  }, 0);
  timers.setTimeout(() => {
    if (!config.shadowGate) {
      backends.new.orders = backends.candidate.orders;
      events.push({ atMs: timers.now(), action: 'deploy v2 to new' });
      return;
    }
    // Dark launch first: v2 takes only shadow traffic for the soak.
    const before = { ...shadower.statsOf('orders_get') };
    const prev = rules.current.routes.orders_get.shadowPercent;
    rules.update('orders_get', { shadowTarget: 'candidate', shadowPercent: w.soakShadowPercent }, 'deploy v2 as candidate');
    events.push({ atMs: timers.now(), action: 'deploy v2 to shadow' });
    timers.setTimeout(() => {
      const s = shadower.statsOf('orders_get');
      const mm = s.mismatch - before.mismatch;
      const compared = mm + s.match - before.match;
      const ok = shadowGate({ compared, mismatches: mm, errors: s.error - before.error }, { maxBad: w.maxMismatch, minCompared: w.minCompared });
      candidate = { compared, mismatches: mm, mismatchPct: r2((mm / Math.max(1, compared)) * 100), verdict: ok ? 'promoted' : 'rejected' };
      if (ok) backends.new.orders = backends.candidate.orders;
      rules.update('orders_get', { shadowTarget: 'new', shadowPercent: prev }, `candidate ${candidate.verdict}`);
      events.push({ atMs: timers.now(), action: `v2 ${candidate.verdict}`, mismatchPct: candidate.mismatchPct });
    }, w.soakSec * 1000);
  }, w.bugAtSec * 1000);
  timers.setTimeout(() => {
    cdc.crash();
    events.push({ atMs: timers.now(), action: 'CDC consumer crashed' });
  }, w.cdcCrashAtSec * 1000);
  timers.setTimeout(() => {
    cdc.start();
    events.push({ atMs: timers.now(), action: 'CDC consumer restarted from checkpoint' });
  }, w.cdcRestartAtSec * 1000);
  if (!config.autoRollback) {
    timers.setTimeout(() => {
      if (orders.state === 'rolling' || orders.state === 'done') orders.rollback('manual');
    }, (w.bugAtSec + w.manualRollbackAfterSec) * 1000);
  }

  for (const r of requests) {
    timers.setTimeout(async () => {
      const u = users[r.user];
      const headers = { 'x-request-id': r.id, 'x-user-id': u.id, 'x-tenant-id': u.tenant };
      let req;
      if (r.route === 'orders_get') {
        const mine = ordersOf.get(u.customerId);
        const id = mine?.length ? mine[Math.floor(r.pick * mine.length)] : allOrders[Math.floor(r.pick * allOrders.length)];
        if (u.minLsn) headers['x-min-lsn'] = String(u.minLsn);
        req = { method: 'GET', path: `/orders/${id}`, headers };
      } else if (r.route === 'customers_get') {
        if (u.minLsn) headers['x-min-lsn'] = String(u.minLsn);
        req = { method: 'GET', path: `/customers/${u.customerId}`, headers };
      } else if (r.route === 'orders_create') {
        const lines = Array.from({ length: r.lines }, (_, i) => ({ sku: `SKU-${1 + ((r.price + i * 37) % 500)}`, qty: 1 + (i % 2), priceCents: r.price + i * 100 }));
        req = { method: 'POST', path: '/orders', headers: { ...headers, 'idempotency-key': r.id }, body: { customerId: u.customerId, currency: currencyOf.get(u.tenant), lines } };
      } else {
        req = { method: 'PUT', path: `/customers/${u.customerId}`, headers, body: { email: `user${r.user}.${r.id}@${u.tenant}.example` } };
      }
      const res = await facade.handle(req);
      if (res.headers['x-min-lsn']) u.minLsn = Number(res.headers['x-min-lsn']);
      if (r.route === 'orders_create' && res.status === 201) {
        if (!ordersOf.has(u.customerId)) ordersOf.set(u.customerId, []);
        ordersOf.get(u.customerId).push(res.body.id);
      }
      rows.push({ at: r.at, route: r.route, backend: res.meta.backend, reason: res.meta.reason, status: res.status, addedMs: res.meta.addedMs, eur: res.status === 500 && r.route === 'orders_get' });
    }, r.at);
  }
  await timers.run(w.durationSec * 1000);
  orders.stop();
  customers.stop();
  cdc.stop();
  await timers.run(w.durationSec * 1000 + 10_000);

  // Per stage of the orders_get rollout.
  const stages = w.stages.map((pct, i) => {
    const from = i * w.stageSec * 1000;
    const to = from + w.stageSec * 1000;
    const inStage = rows.filter((x) => x.route === 'orders_get' && x.at >= from && x.at < to);
    const onNew = inStage.filter((x) => x.backend === 'new');
    const newErrors = onNew.filter((x) => x.status >= 500).length;
    const userErrors = inStage.filter((x) => x.status >= 500).length;
    const ev = orders.events.filter((e) => e.atMs >= from && e.atMs < to && e.action === 'rollback');
    return {
      stage: `${pct}%`,
      minutes: `${from / 60000}-${to / 60000}`,
      requests: inStage.length,
      toNew: onNew.length,
      toNewPct: r2((onNew.length / Math.max(1, inStage.length)) * 100),
      newErrors,
      newErrorPct: r2((newErrors / Math.max(1, onNew.length)) * 100),
      userErrorPct: r2((userErrors / Math.max(1, inStage.length)) * 100),
      action: ev.length ? `rollback at ${fmtMin(ev[0].atMs)} (${ev[0].reason})` : orders.state === 'rolled_back' && orders.events.find((e) => e.action === 'rollback').atMs < from ? 'held on legacy' : 'promote',
    };
  });
  const rb = orders.events.find((e) => e.action === 'rollback');
  const added = rows.map((x) => x.addedMs);
  const sh = shadower.report().routes;
  const cmp = Object.values(sh).reduce((t, s) => ({ match: t.match + s.match, mismatch: t.mismatch + s.mismatch, lag: t.lag + s.lag, dropped: t.dropped + s.dropped }), { match: 0, mismatch: 0, lag: 0, dropped: 0 });
  return {
    config: config.name,
    stages,
    totals: {
      requests: rows.length,
      userErrors5xx: rows.filter((x) => x.status >= 500).length,
      bugErrors: rows.filter((x) => x.eur).length,
      rollbackAt: rb ? fmtMin(rb.atMs) : 'none',
      bugToRollbackSec: rb ? Math.round((rb.atMs - w.bugAtSec * 1000) / 1000) : null,
      ordersFinal: orders.state === 'rolled_back' ? 'legacy' : `${rules.current.routes.orders_get.percent}% on new`,
      customersFinal: customers.state === 'rolled_back' ? 'legacy' : `${rules.current.routes.customers_get.percent}% on new`,
      candidate,
    },
    shadow: { compared: cmp.match + cmp.mismatch, mismatches: cmp.mismatch, lag: cmp.lag, dropped: cmp.dropped, mismatchPct: r2((cmp.mismatch / Math.max(1, cmp.match + cmp.mismatch)) * 100) },
    data: {
      cdcApplied: cdc.stats.applied,
      cdcDuplicatesAfterCrash: cdc.stats.duplicate,
      maxDriftKeys: Math.max(...drift),
      meanDriftKeys: r2(drift.reduce((t, x) => t + x, 0) / drift.length),
      maxLagMs: Math.round(Math.max(...lagMs)),
      p50LagMs: Math.round(percentile(lagMs, 50)),
      finalDriftKeys: ['ORD_HDR', 'CUST_MST'].reduce((t, tb) => t + driftKeys({ source: world.legacy, target: world.newStore, table: tb }), 0),
      staleReadsPrevented: rows.filter((x) => x.reason === 'rw_token').length,
    },
    facadeAddedMs: { p50: r2(percentile(added, 50)), p95: r2(percentile(added, 95)), p99: r2(percentile(added, 99)), max: r2(Math.max(...added)) },
    charges: { real: world.payments.charges.length, doubleCharges: world.payments.doubleCharges() },
    events: [...events, ...orders.events.map((e) => ({ ...e, scope: 'orders_get' }))].sort((a, b) => a.atMs - b.atMs).map((e) => ({ at: fmtMin(e.atMs), ...Object.fromEntries(Object.entries(e).filter(([k]) => k !== 'atMs')) })),
  };
}

const fmtMin = (ms) => `${Math.floor(ms / 60000)}:${String(Math.round((ms % 60000) / 1000)).padStart(2, '0')}`;

/** Runs every configuration on the same requests. */
export async function runAll(w = WORKLOAD) {
  const requests = makeRequests(w);
  const results = [];
  for (const c of CONFIGS) results.push(await runConfig(c, requests, w));
  return {
    workload: { requests: requests.length, durationSec: w.durationSec, requestsPerSec: w.requestsPerSec, users: w.users, mix: w.mix, stages: w.stages, stageSec: w.stageSec, shadowPercent: w.shadowPercent, bugAtSec: w.bugAtSec, slo: w.slo, burnRateThreshold: w.burnRateThreshold, windowsSec: w.windowsSec, latency: w.latency, cdc: w.cdc },
    results,
  };
}
