/**
 * The worked examples. Each function runs the real lesson code on a
 * virtual clock and returns plain JSON, which `make golden` writes to
 * tests/regression/golden/<name>.json and the golden test compares on
 * every run.
 *
 * @author Animesh Kumar Dubey
 */

import { AsyncInvoker } from '../src/async.js';
import { mulberry32, SimClock } from '../src/clock.js';
import { breakEvenRps, costTable, memoryTuning, PRICES, provisionedMonthly, usageCost } from '../src/cost.js';
import { capacityPlan } from '../src/capacity.js';
import { ConnectionProxy, Database, DirectPools } from '../src/db.js';
import { CHECKOUT, CHECKOUT_SEQUENTIAL, createServices, functionDefs, productId } from '../src/functions.js';
import { chargeBatchHandler, chargeHandler, CHARGE_MODES } from '../src/idempotency.js';
import { createLogger, LogStore } from '../src/log.js';
import { percentile } from '../src/metrics.js';
import { Orchestrator } from '../src/orchestrator.js';
import { ConfigError, Platform } from '../src/platform.js';
import { assignLanes, EventSourceMapping, MessageQueue, partitionFor } from '../src/queue.js';

const r2 = (x) => Math.round(x * 100) / 100;
const EPOCH = Date.UTC(2026, 11, 18, 9, 0, 0); // log timestamps of the examples

/** The sim-profile definition of one of the shop's functions, with overrides. */
function shopDef(name, services, overrides = {}) {
  return { ...functionDefs({ profile: 'sim', services }).find((d) => d.name === name), ...overrides };
}

/** A platform on a virtual clock. */
function world({ accountLimit = 1000, minUnreserved = 100, db = null, seed = 1, logs = false, start = 0, services = null } = {}) {
  const clock = new SimClock(start);
  const store = new LogStore({ max: 100_000 });
  const svc = services ?? createServices({ clock });
  const platform = new Platform({
    clock, rand: mulberry32(seed), accountLimit, minUnreserved, db: db ? db(clock) : null, services: svc,
    ...(logs ? { logger: createLogger({ sink: store.sink, clock, base: { service: 'faas' } }) } : {}),
  });
  return { clock, platform, store, services: svc };
}

const byId = (a, b) => (a.requestId < b.requestId ? -1 : 1);
const brief = (r) => ({
  requestId: r.requestId, instanceId: r.instanceId ?? null, provisioned: r.provisioned ?? false, outcome: r.outcome, coldStart: r.coldStart, initMs: r.initMs, durationMs: r.durationMs,
  billedMs: r.billedMs, initBilledMs: r.initBilledMs, latencyMs: r.latencyMs,
});

// ---------------------------------------------------------------------------
// 1. Cold starts, warm starts, scale to zero, provisioned concurrency
// ---------------------------------------------------------------------------
export function coldStartScenario() {
  const { clock, platform, store, services } = world({ logs: true, start: EPOCH });
  platform.register(shopDef('get-product', services, { usesDb: false }));
  const at = (ms, fn) => clock.after(EPOCH + ms - clock.now(), fn);
  const timeline = [];
  const call = (ms, what) => at(ms, () => platform.invoke('get-product', { productId: 'p-0042' }, {}, (r) => timeline.push({ atMs: ms, what, ...brief(r) })));
  call(0, 'first request');
  call(1000, 'one second later');
  for (let i = 0; i < 5; i++) call(2000, 'burst of 5 at once');
  call(10_000, 'after the burst');
  call(2000 + 300_000 + 60_000, 'after 6 quiet minutes');
  clock.run(EPOCH + 400_000);
  const s = platform.stats('get-product');
  const report = store.find(timeline[0].requestId)[0];
  const warm = store.find(timeline[1].requestId)[0];

  // The same burst with 2 provisioned instances (ready before the burst).
  const p = world({ seed: 1 });
  p.platform.register(shopDef('get-product', p.services, { usesDb: false }));
  p.platform.setConcurrency('get-product', { provisioned: 2 });
  const burst = [];
  p.clock.after(2000, () => {
    for (let i = 0; i < 5; i++) p.platform.invoke('get-product', { productId: 'p-0042' }, {}, (r) => burst.push(brief(r)));
  });
  p.clock.run(10_000);
  const ps = p.platform.stats('get-product');

  // A warm instance is not a clean one: a module-level cache that grows 6 MB per invocation.
  const l = world({ seed: 2 });
  l.platform.register({ name: 'leaky', memoryMb: 256, baseMemMb: 70, leakMbPerInvocation: 6, initMs: () => 200, model: () => ({ cpuMs: 5, ioMs: 5, memMb: 40 }) });
  const leak = [];
  const next = () => l.platform.invoke('leaky', {}, {}, (r) => {
    leak.push(r);
    if (leak.length < 40) l.clock.after(100, next); // one request at a time, so one warm instance serves them all
  });
  l.clock.after(0, next);
  l.clock.run(60_000);
  const firstOom = leak.findIndex((r) => r.outcome === 'oom');
  timeline.sort(byId);
  burst.sort(byId);
  return {
    timeline,
    stats: { invocations: s.invocations, coldStarts: s.coldStarts, warmStarts: s.warmStarts, instancesCreated: s.instancesCreated, scaledToZero: s.destroyed.idle, billedMs: s.billedMs, initBilledMs: s.initBilledMs },
    reportLines: [report, warm],
    provisioned: { provisioned: 2, burst, coldStarts: ps.coldStarts, provisionedStarts: ps.provisionedStarts, provisionedGbSeconds: ps.provisionedGbSeconds },
    leak: {
      memoryMb: 256, baseMemMb: 70, leakMbPerInvocation: 6, invocationMb: 40, firstOomAt: firstOom + 1, maxMemoryUsedMb: leak[firstOom].maxMemoryUsedMb,
      usedMbBefore: leak.slice(0, firstOom).map((r) => r.maxMemoryUsedMb).filter((_, i) => i % 5 === 0),
      nextIsCold: leak[firstOom + 1].coldStart, ooms: leak.filter((r) => r.outcome === 'oom').length, of: leak.length, instancesCreated: l.platform.stats('leaky').instancesCreated,
    },
  };
}

// ---------------------------------------------------------------------------
// 2. Concurrency limits and throttling
// ---------------------------------------------------------------------------
function apiAndBatch(w) {
  w.platform.register({ name: 'api', memoryMb: 512, initMs: () => 200, model: () => ({ cpuMs: 10, ioMs: 20, memMb: 20 }) });
  w.platform.register({ name: 'batch', memoryMb: 1024, timeoutMs: 30_000, initMs: () => 300, model: () => ({ cpuMs: 500, ioMs: 1500, memMb: 200 }) });
}

function burstOf(w, name, n, atMs = 0) {
  const out = { ok: 0, throttled: 0, reasons: {} };
  w.clock.after(atMs, () => {
    for (let i = 0; i < n; i++) {
      w.platform.invoke(name, {}, {}, (r) => {
        if (r.outcome === 'throttled') {
          out.throttled++;
          out.reasons[r.throttleReason] = (out.reasons[r.throttleReason] ?? 0) + 1;
        } else if (r.outcome === 'ok') out.ok++;
      });
    }
  });
  return out;
}

export function concurrencyScenario() {
  const rows = [];
  const row = (name, w, results) => rows.push({ case: name, ...results, peakAccount: w.platform.peakAccount });

  let w = world({ accountLimit: 100, minUnreserved: 20 });
  apiAndBatch(w);
  let a = burstOf(w, 'api', 150);
  w.clock.run(60_000);
  row('150 API requests at once, account limit 100', w, { api: a });

  w = world({ accountLimit: 100, minUnreserved: 20 });
  apiAndBatch(w);
  w.platform.setConcurrency('api', { reserved: 30 });
  a = burstOf(w, 'api', 150);
  w.clock.run(60_000);
  row('same, API reserved 30 (a cap)', w, { api: a });

  w = world({ accountLimit: 100, minUnreserved: 20 });
  apiAndBatch(w);
  let b = burstOf(w, 'batch', 100);
  a = burstOf(w, 'api', 20, 500);
  w.clock.run(60_000);
  row('batch job takes 100, then 20 API requests', w, { batch: b, api: a });

  w = world({ accountLimit: 100, minUnreserved: 20 });
  apiAndBatch(w);
  w.platform.setConcurrency('api', { reserved: 30 });
  b = burstOf(w, 'batch', 100);
  a = burstOf(w, 'api', 20, 500);
  w.clock.run(60_000);
  row('same, API reserved 30 (a guarantee)', w, { batch: b, api: a });

  w = world({ accountLimit: 1000 });
  apiAndBatch(w);
  w.platform.fns.get('api').def.scale = { perWindow: 20, windowMs: 1000 };
  a = burstOf(w, 'api', 50);
  const later = burstOf(w, 'api', 50, 1500);
  w.clock.run(60_000);
  row('scaling rate 20 new instances a second, 50 at once, again 1.5 s later', w, { api: a, apiLater: later });

  // Synchronous callers get a 429; asynchronous events wait in the queue and are retried.
  w = world({ accountLimit: 100, minUnreserved: 20 });
  apiAndBatch(w);
  let lastFinishMs = 0;
  const inv = new AsyncInvoker({ platform: w.platform, clock: w.clock, rand: mulberry32(9), onSuccess: () => { lastFinishMs = w.clock.now(); } });
  w.clock.after(0, () => {
    for (let i = 0; i < 300; i++) inv.invoke('batch', {});
  });
  w.clock.run(600_000);
  const bs = w.platform.stats('batch');
  row('300 batch events invoked asynchronously, account limit 100', w, {
    async: { accepted: inv.stats.accepted, succeeded: inv.stats.succeeded, throttleRetries: inv.stats.throttleRetries, deadLettered: inv.stats.deadLettered, lastFinishedSec: r2(lastFinishMs / 1000) },
    batchPeak: bs.peakConcurrency,
  });

  const refusals = [];
  w = world({ accountLimit: 100, minUnreserved: 20 });
  apiAndBatch(w);
  for (const [fn, o] of [['api', { reserved: 90 }], ['api', { reserved: 30, provisioned: 40 }], ['api', { reserved: 50 }], ['batch', { reserved: 40 }]]) {
    try {
      w.platform.setConcurrency(fn, o);
      refusals.push({ function: fn, ...o, accepted: true });
    } catch (err) {
      if (!(err instanceof ConfigError)) throw err;
      refusals.push({ function: fn, ...o, accepted: false, error: err.message });
    }
  }
  return { rows, refusals };
}

// ---------------------------------------------------------------------------
// 3. Async invocation, retries, dead letters, and the double charge
// ---------------------------------------------------------------------------
function asyncRetries() {
  const w = world({ logs: true });
  w.platform.register({ name: 'flaky', memoryMb: 256, initMs: () => 150, model: () => ({ cpuMs: 2, ioMs: 20, memMb: 10 }), handler: () => {
    throw Object.assign(new Error('upstream 503'), { name: 'UpstreamError' });
  } });
  const inv = new AsyncInvoker({ platform: w.platform, clock: w.clock, rand: mulberry32(3) });
  const rid = inv.invoke('flaky', { orderId: 'ord-1' }, { requestId: 'evt-flaky-1' });
  w.clock.run(600_000);
  const attempts = w.store.find(rid).map((l) => ({ atSec: r2((Date.parse(l.ts) - 0) / 1000), attempt: l.attempt, outcome: l.outcome, coldStart: l.coldStart, error: l.error }));

  // Reserved 0 stops a function: every event is throttled until it is too old.
  const t = world();
  t.platform.register({ name: 'stopped', memoryMb: 256, model: () => ({ cpuMs: 1, ioMs: 1, memMb: 5 }) });
  t.platform.setConcurrency('stopped', { reserved: 0 });
  const tinv = new AsyncInvoker({ platform: t.platform, clock: t.clock, rand: mulberry32(4), maxEventAgeMs: 120_000 });
  for (let i = 0; i < 10; i++) tinv.invoke('stopped', { n: i });
  t.clock.run(600_000);

  // A 90 s outage of a dependency: retries 1 and 2 minutes later carry most events through.
  const o = world();
  o.platform.register({ name: 'sync-crm', memoryMb: 256, initMs: () => 150, model: () => ({ cpuMs: 2, ioMs: 40, memMb: 10 }), handler: (_e, ctx) => {
    if (ctx.now() < 90_000) throw Object.assign(new Error('CRM unavailable'), { name: 'UpstreamError' });
    return { ok: true };
  } });
  const oinv = new AsyncInvoker({ platform: o.platform, clock: o.clock, rand: mulberry32(5) });
  for (let i = 0; i < 120; i++) o.clock.after(i * 1000, () => oinv.invoke('sync-crm', { n: i }));
  o.clock.run(900_000);
  return {
    failing: { requestId: rid, attempts, dlq: inv.dlq.items.map((d) => ({ reason: d.reason, attempts: d.attempts, ageMs: d.ageMs, lastError: d.lastError })) },
    throttledUntilTooOld: { events: 10, maxEventAgeSec: 120, throttleRetries: tinv.stats.throttleRetries, deadLettered: tinv.dlq.byReason },
    outage: { events: 120, outageSec: 90, succeeded: oinv.stats.succeeded, attempts: oinv.stats.attemptsHistogram, deadLettered: oinv.stats.deadLettered },
  };
}

/** One cell of the double-charge matrix: a cause of duplicate delivery x a charge mode. */
function chargeCell(cause, mode) {
  const clock = new SimClock();
  const services = createServices({ clock, chargeMode: mode, leaseMs: 10_000, replicaLagMs: 100 });
  const deps = { store: services.store, provider: services.provider, mode };
  const platform = new Platform({ clock, rand: mulberry32(11), services });
  const orders = Array.from({ length: 20 }, (_, i) => ({ orderId: `ord-${String(i + 1).padStart(3, '0')}`, amountCents: 1000 + i }));
  const done = (id) => services.store.records.get(id)?.status === 'COMPLETED';
  // The card network takes 800 ms; a replay answered from the store takes 5 ms.
  const model = (e) => ({ cpuMs: 1, ioMs: (e.Records ? done(e.Records[0].body.orderId) : done(e.orderId)) ? 5 : 800, memMb: 10 });
  let deliveries = 0;
  if (cause === 'client retried the request') {
    platform.register({ name: 'charge', memoryMb: 256, timeoutMs: 6000, model, handler: chargeHandler(deps) });
    orders.forEach((o, i) => {
      clock.after(i * 50, () => platform.invoke('charge', o, {}, () => deliveries++));
      clock.after(i * 50 + 5000, () => platform.invoke('charge', o, {}, () => deliveries++));
    });
  } else if (cause === 'two deliveries at once') {
    platform.register({ name: 'charge', memoryMb: 256, timeoutMs: 6000, model, handler: chargeHandler(deps) });
    const inv = new AsyncInvoker({ platform, clock, rand: mulberry32(12), retryDelaysMs: [1000, 2000] });
    orders.forEach((o, i) => clock.after(i * 50, () => {
      inv.invoke('charge', o);
      inv.invoke('charge', o);
    }));
    clock.run(60_000);
    deliveries = inv.stats.succeeded + inv.stats.retries + inv.stats.deadLettered;
  } else if (cause === 'timeout after the charge, then a retry') {
    // The first minute the card network is slow (1,200 ms) and the function's timeout is 1 s.
    const slow = (e) => ({ cpuMs: 1, ioMs: done(e.orderId) ? 5 : clock.now() < 60_000 ? 1200 : 800, memMb: 10 });
    platform.register({ name: 'charge', memoryMb: 256, timeoutMs: 1000, model: slow, handler: chargeHandler(deps) });
    const inv = new AsyncInvoker({ platform, clock, rand: mulberry32(13) });
    orders.forEach((o, i) => clock.after(i * 50, () => inv.invoke('charge', o)));
    clock.run(600_000);
    deliveries = inv.stats.succeeded + inv.stats.retries + inv.stats.deadLettered;
  } else {
    // A queue whose visibility timeout (500 ms) is shorter than the function (800 ms).
    platform.register({ name: 'charge', memoryMb: 256, timeoutMs: 6000, model, handler: chargeBatchHandler(deps) });
    const q = new MessageQueue({ name: 'payments', clock, visibilityTimeoutMs: 500, maxReceives: 5 });
    new EventSourceMapping({ queue: q, platform, functionName: 'charge', clock, batchSize: 1, maxConcurrency: 10 }).start();
    orders.forEach((o, i) => clock.after(i * 50, () => q.send(o.orderId, o)));
    clock.run(60_000);
    deliveries = q.stats.deliveries;
  }
  clock.run(600_000);
  const s = services.provider.summary();
  return { cause, mode, orders: orders.length, deliveries, charges: services.provider.stats.charges, extraCharges: s.extraCharges, providerKeyReplays: services.provider.stats.keyReplays, storeHits: services.store.stats.hits, inProgressSeen: services.store.stats.inProgress };
}

export const DUPLICATE_CAUSES = Object.freeze(['client retried the request', 'two deliveries at once', 'timeout after the charge, then a retry', 'visibility timeout shorter than the function']);

export function asyncScenario() {
  const matrix = [];
  for (const cause of DUPLICATE_CAUSES) for (const mode of CHARGE_MODES) matrix.push(chargeCell(cause, mode));
  return { ...asyncRetries(), doubleCharge: matrix };
}

// ---------------------------------------------------------------------------
// 4. Database connections: per-instance pools against a proxy
// ---------------------------------------------------------------------------
export const DB_CASES = Object.freeze([
  { name: 'direct, pool of 10 per instance', make: (db) => () => new DirectPools({ db, poolSize: 10 }) },
  { name: 'direct, pool of 1 per instance', make: (db) => () => new DirectPools({ db, poolSize: 1 }) },
  { name: 'proxy, 80 connections', make: (db) => (clock) => new ConnectionProxy({ db, clock, maxConnections: 80, borrowTimeoutMs: 2000 }) },
]);

export function connectionsScenario() {
  const rows = DB_CASES.map((c) => {
    const db = new Database({ maxConnections: 100, connectMs: 25 });
    const w = world({ db: c.make(db), seed: 21 });
    w.platform.register(shopDef('get-product', w.services));
    const rand = mulberry32(22);
    const lat = [];
    const errors = {};
    let ok = 0;
    let n = 0;
    // 1,500 requests a second for 10 s, then quiet.
    for (let t = 0; t < 10_000; t += 1000 / 1500) {
      w.clock.after(t, () => {
        n++;
        w.platform.invoke('get-product', { productId: productId(1 + Math.floor(rand() * 500)) }, {}, (r) => {
          if (r.outcome === 'ok') {
            ok++;
            lat.push(r.latencyMs);
          } else errors[r.errorType ?? r.outcome] = (errors[r.errorType ?? r.outcome] ?? 0) + 1;
        });
      });
    }
    w.clock.run(70_000);
    const f = w.platform.fns.get('get-product');
    const heldIdle = c.name.startsWith('direct') ? w.platform.db.heldByIdle(f.instances.values()) : 0;
    const s = w.platform.stats('get-product');
    const ds = w.platform.db.stats;
    return {
      case: c.name, requests: n, ok, errorPct: r2((100 * (n - ok)) / n), errors, dbPeak: db.stats.peak, dbRefused: db.stats.refused, dbOpenAfter60sIdle: db.inUse,
      heldByIdleInstances: heldIdle, instancesCreated: s.instancesCreated, initErrors: s.initErrors, peakInstances: s.peakInstances,
      p50Ms: r2(percentile(lat, 50)), p99Ms: r2(percentile(lat, 99)), proxyWaited: ds.waited ?? 0, proxyMaxWaitMs: r2(ds.maxWaitMs ?? 0), proxyTimeouts: ds.timeouts ?? 0,
    };
  });
  return { database: { maxConnections: 100, connectMs: 25 }, load: { rps: 1500, seconds: 10 }, rows };
}

// ---------------------------------------------------------------------------
// 5. Fan-out with an orchestrator
// ---------------------------------------------------------------------------
function workflowWorld(seed = 31) {
  const w = world({ seed });
  for (const d of functionDefs({ profile: 'sim', services: w.services })) w.platform.register(d);
  return { ...w, orch: new Orchestrator({ platform: w.platform, clock: w.clock }) };
}

const ITEMS = Array.from({ length: 8 }, (_, i) => ({ sku: productId(i + 1), qty: 1 + (i % 3) }));
const order = (id, items = ITEMS) => ({ orderId: id, customerId: 'c-7', items });

export function orchestrationScenario() {
  const runs = [];
  for (const [label, machine, parentMemoryMb] of [['parallel map (step functions style)', CHECKOUT, 0], ['one step at a time, a function waiting on each', CHECKOUT_SEQUENTIAL, 512]]) {
    // One execution warms the functions; the one measured starts 10 s later, as at steady traffic.
    const w = workflowWorld();
    w.orch.start(machine, order('ord-099'), { parentMemoryMb });
    let ex = null;
    w.clock.after(10_000, () => { ex = w.orch.start(machine, order('ord-100'), { parentMemoryMb }); });
    w.clock.run(60_000);
    const v = w.orch.view(ex);
    const waiting = v.parentGbSeconds ?? 0;
    const perMillion = (x) => r2(x * 1e6);
    const compute = (v.gbSeconds + waiting) * PRICES.gbSecond;
    const requests = ((v.invocations + (parentMemoryMb ? 1 : 0)) * PRICES.requestPerMillion) / 1e6;
    const transitions = parentMemoryMb ? 0 : (v.transitions * PRICES.transitionsPerThousand) / 1000;
    runs.push({
      style: label, status: v.status, durationMs: v.durationMs, transitions: parentMemoryMb ? 0 : v.transitions, invocations: v.invocations + (parentMemoryMb ? 1 : 0),
      coldStarts: v.coldStarts, maxParallel: v.maxParallel, stepGbSeconds: v.gbSeconds, waitingGbSeconds: waiting,
      usdPerMillion: { compute: perMillion(compute), requests: perMillion(requests), transitions: perMillion(transitions), total: perMillion(compute + requests + transitions) },
      states: v.history.filter((h) => h.type === 'StateEntered').map((h) => `${h.state} +${h.atMs} ms`),
    });
  }
  // A sold-out item: the map fails, the catch releases what was reserved.
  const f = workflowWorld();
  const before = f.services.stock.get(productId(1));
  const ex = f.orch.start(CHECKOUT, order('ord-101', [...ITEMS.slice(0, 3), { sku: 'sold-out', qty: 1 }]));
  f.clock.run(60_000);
  const fv = f.orch.view(ex);
  const failure = {
    status: fv.status, error: fv.error, events: fv.history.filter((h) => ['MapFailed', 'CatchTaken', 'StateEntered', 'ExecutionFailed'].includes(h.type)).map((h) => `${h.type}${h.state ? ` ${h.state}` : ''} +${h.atMs} ms`),
    stockBefore: before, stockAfter: f.services.stock.get(productId(1)), charged: f.services.provider.stats.charges,
  };
  // The card network fails for the first 1.5 s: the Charge state's retries carry the order through.
  const r = workflowWorld();
  r.platform.setFault('charge', { errorRate: 1 });
  r.clock.after(1500, () => r.platform.setFault('charge', { errorRate: 0 }));
  const rex = r.orch.start(CHECKOUT, order('ord-102'));
  r.clock.run(60_000);
  const rv = r.orch.view(rex);
  const retried = { status: rv.status, retries: rv.retries, charge: rv.history.filter((h) => h.state === 'Charge' && h.type !== 'StateEntered').map((h) => `${h.type} +${h.atMs} ms`), charged: r.services.provider.stats.charges };
  // The same checkout with a fault past the charge, or in it: how each one ends, and who has the money.
  const compensated = [
    ['notify never works', { notify: { errorRate: 1 } }, null],
    ['every charge times out (after the card was charged)', { charge: { extraMs: 8000 } }, null],
    ['refund times out for 20 s (after it paid back)', { notify: { errorRate: 1 }, refund: { extraMs: 8000 } }, 20_000],
    ['refund never works', { notify: { errorRate: 1 }, refund: { errorRate: 1 } }, null],
  ].map(([fault, faults, refundBackMs]) => {
    const w = workflowWorld();
    for (const [fn, f2] of Object.entries(faults)) w.platform.setFault(fn, f2);
    if (refundBackMs) w.clock.after(refundBackMs, () => w.platform.setFault('refund', {}));
    const cx = w.orch.start(CHECKOUT, order('ord-103'));
    w.clock.run(120_000);
    const p = w.services.provider.stats;
    return {
      fault, status: cx.status, endedIn: Object.keys(w.orch.stats.failedIn)[0], refundTries: cx.history.filter((h) => h.type === 'TaskScheduled' && h.state === 'Refund').length,
      durationMs: r2(cx.endedAt - cx.startedAt), charges: p.charges, chargedCents: p.amountCents, refunds: p.refunds, refundedCents: p.refundedCents, stockAfter: w.services.stock.get(productId(1)),
    };
  });
  // 100 checkouts at once: the map's maxConcurrency bounds the burst on reserve-stock.
  const fanout = [10, 2].map((mc) => {
    const w = workflowWorld();
    const m = { ...CHECKOUT, states: { ...CHECKOUT.states, Reserve: { ...CHECKOUT.states.Reserve, maxConcurrency: mc } } };
    const exs = [];
    for (let i = 0; i < 100; i++) exs.push(w.orch.start(m, order(`ord-${200 + i}`)));
    w.clock.run(120_000);
    const durations = exs.map((e) => e.endedAt - e.startedAt);
    const rs = w.platform.stats('reserve-stock');
    return { maxConcurrency: mc, executions: 100, succeeded: exs.filter((e) => e.status === 'SUCCEEDED').length, reservePeakConcurrency: rs.peakConcurrency, reserveColdStarts: rs.coldStarts, p50Ms: r2(percentile(durations, 50)), p99Ms: r2(percentile(durations, 99)) };
  });
  return { runs, failure, retried, compensated, fanout };
}

// ---------------------------------------------------------------------------
// 6. Partitions, rebalancing and per-key order
// ---------------------------------------------------------------------------
/** The fewest lanes that must move to go from `a` to `b` balanced consumers. */
function leastMoves(lanes, a, b) {
  // The busiest consumers stay busiest: each consumer that stays keeps min(old, new) lanes.
  const keep = (n, i) => Math.floor(lanes / n) + (i < lanes % n ? 1 : 0);
  let kept = 0;
  for (let i = 0; i < Math.min(a, b); i++) kept += Math.min(keep(a, i), keep(b, i));
  return lanes - kept;
}

export function partitionsScenario() {
  const counts = new Array(8).fill(0);
  for (let i = 0; i < 10_000; i++) counts[partitionFor(`cust-${i}`, 8)]++;
  const mean = 10_000 / 8;
  const routing = { keys: 10_000, partitions: 8, counts, maxOverMean: r2(Math.max(...counts) / mean) };

  const steps = [10, 12, 16, 24, 32, 20];
  const rebalance = ['sticky', 'modulo'].map((strategy) => {
    let prev = assignLanes(32, 8, strategy).owner;
    let from = 8;
    return {
      strategy,
      steps: steps.map((n) => {
        const r = assignLanes(32, n, strategy, prev);
        const out = { from, to: n, moved: r.moved, minLanes: Math.min(...r.counts), maxLanes: Math.max(...r.counts) };
        out.leastPossible = leastMoves(32, from, n);
        prev = r.owner;
        from = n;
        return out;
      }),
    };
  });

  // Per-key order under concurrency: 3,000 events on 50 keys, 5% of batches fail once.
  const order = ['unordered', 'ordered'].map((mode) => {
    const clock = new SimClock();
    const platform = new Platform({ clock, rand: mulberry32(41) });
    const failRand = mulberry32(42);
    const seen = new Map();
    let inversions = 0;
    const lastWrite = new Map();
    platform.register({
      name: 'apply', memoryMb: 1769, initMs: () => 150, model: (e) => ({ cpuMs: 1 + 0.5 * e.Records.length, ioMs: 20, memMb: 10 }),
      handler: (e) => {
        if (failRand() < 0.05) throw new Error('downstream blip');
        for (const r of e.Records) {
          const list = seen.get(r.key) ?? [];
          if (list.length && r.seq < Math.max(...list)) inversions++;
          list.push(r.seq);
          seen.set(r.key, list);
          lastWrite.set(r.key, r.seq);
        }
      },
    });
    const q = new MessageQueue({ name: 'events', clock, partitions: 4, ordered: mode === 'ordered', lanesPerPartition: 2, visibilityTimeoutMs: 30_000, maxReceives: 5 });
    const esm = new EventSourceMapping({ queue: q, platform, functionName: 'apply', clock, batchSize: 5, maxConcurrency: 8, retryDelayMs: 300 }).start();
    const rand = mulberry32(43);
    for (let i = 0; i < 3000; i++) clock.after(i * 2, () => q.send(`acct-${1 + Math.floor(rand() * 50)}`, { n: i }));
    clock.run(120_000);
    let stale = 0;
    for (const [k, s] of lastWrite) if (s !== q.keySeq.get(k)) stale++;
    const sample = (seen.get('acct-7') ?? []).slice(0, 24);
    return { mode, events: 3000, keys: 50, inversions, keysEndingStale: stale, failedBatches: esm.stats.failedBatches, acct7FirstApplied: sample };
  });

  // A hot key: one account with 30% of the events. Lanes cannot split one key without losing its order.
  const lanesHot = new Array(32).fill(0);
  const rand = mulberry32(44);
  const q = new MessageQueue({ name: 'hot', clock: new SimClock(), partitions: 8, ordered: true, lanesPerPartition: 4 });
  for (let i = 0; i < 10_000; i++) {
    const m = q.send(rand() < 0.3 ? 'acct-hot' : `acct-${Math.floor(rand() * 5000)}`, {});
    lanesHot[m.lane]++;
  }
  const hot = { events: 10_000, lanes: 32, hotShare: 0.3, busiestLanePct: r2((100 * Math.max(...lanesHot)) / 10_000), evenLanePct: r2(100 / 32) };
  return { routing, rebalance, order, hot };
}

// ---------------------------------------------------------------------------
// Cost model and capacity (not worked examples; used by the README sections)
// ---------------------------------------------------------------------------
export const API_PROFILE = Object.freeze({ cpuMs: 9, ioMs: 18, memoryMb: 512, coldStartRate: 0.005, initMs: 260, gateway: true });
export const IO_PROFILE = Object.freeze({ cpuMs: 9, ioMs: 250, memoryMb: 512, coldStartRate: 0.005, initMs: 260, gateway: true });
export const FLEET_PROFILE = Object.freeze({ cpuMs: 9, vcpu: 1, memoryGb: 2, targetUtil: 0.6, peakFactor: 3, minContainers: 2 });

export function costScenario() {
  const rates = [0.1, 1, 10, 50, 100, 200, 500, 1000];
  return {
    prices: { ...PRICES },
    memoryTuning: memoryTuning({ cpuMs: API_PROFILE.cpuMs, ioMs: API_PROFILE.ioMs }),
    memoryTuningCpuHeavy: memoryTuning({ cpuMs: 400, ioMs: 20 }),
    profiles: { api: { ...API_PROFILE }, ioHeavy: { ...IO_PROFILE }, fleet: { ...FLEET_PROFILE } },
    breakEvenRps: { api: breakEvenRps(API_PROFILE, FLEET_PROFILE), ioHeavy: breakEvenRps(IO_PROFILE, FLEET_PROFILE) },
    table: costTable(rates, API_PROFILE, FLEET_PROFILE),
    tableIoHeavy: costTable(rates, IO_PROFILE, FLEET_PROFILE),
    provisioned200For512MbMonthly: r2(provisionedMonthly(200, 512)),
    exampleUsage: usageCost({ invocations: 1_000_000, gbSeconds: 25_000, gatewayRequests: 1_000_000 }),
  };
}

export function capacityScenario() {
  return capacityPlan();
}

/** Every golden file of the worked examples, by name. */
export const SCENARIOS = {
  cold_start: coldStartScenario,
  concurrency: concurrencyScenario,
  async: asyncScenario,
  connections: connectionsScenario,
  orchestration: orchestrationScenario,
  partitions: partitionsScenario,
  cost: costScenario,
  capacity: capacityScenario,
};
