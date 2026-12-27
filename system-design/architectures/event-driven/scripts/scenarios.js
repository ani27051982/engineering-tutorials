/**
 * The worked examples. Each function runs the real lesson code (on a
 * virtual clock where time matters) and returns plain JSON, which
 * `make golden` writes to tests/regression/golden/<name>.json and the
 * golden test compares on every run.
 *
 * @author Animesh Kumar Dubey
 */

import { EventBus, hashKey, partitionFor } from '../src/bus.js';
import { mulberry32, SimClock } from '../src/clock.js';
import { ConsumerInstance } from '../src/consumer.js';
import { makeEvent, STATUS } from '../src/events.js';
import { createLogger, LogStore } from '../src/log.js';
import { percentile } from '../src/metrics.js';
import { AnalyticsProjection, NaiveView, OrderView } from '../src/projections.js';
import {
  catalogueRegistry, catalogueUpcasters, checkCompatibility, EventReader, ORDER_PLACED, SchemaRegistry,
} from '../src/schema.js';
import { capacityPlan } from '../src/capacity.js';
import { orderStream, PLATFORM } from '../src/simulation.js';
import { createSystem, READS, SIM_COSTS, subscriptions } from '../src/system.js';
import { reconstructFlow } from '../src/tracing.js';

const r2 = (x) => Math.round(x * 100) / 100;

/** A system on a virtual clock with the simulation's costs, optionally logging into a LogStore. */
function simSystem({ logs = false, ...o } = {}) {
  const clock = new SimClock();
  const store = new LogStore({ max: 1_000_000 });
  const logger = logs ? createLogger({ sink: store.sink, clock }) : undefined;
  const sys = createSystem({
    clock, costs: SIM_COSTS, callbackMs: PLATFORM.callbackMs, fetchWaitMs: PLATFORM.fetchWaitMs, batchOverheadMs: PLATFORM.batchOverheadMs,
    maxBatch: PLATFORM.maxBatch, retry: PLATFORM.retry, sessionTimeoutMs: PLATFORM.sessionTimeoutMs, ...(logger ? { logger } : {}), ...o,
  }).start();
  return { clock, sys, store };
}

const LONDON = { customerId: 'c-42', restaurantId: 'r-7', city: 'London', items: [{ sku: 'pad-thai', qty: 2, price: 11.5 }, { sku: 'spring-rolls', qty: 1, price: 4.5 }] };

/** Places `n` orders from the workload stream, one every `gapMs`. */
function placeMany(clock, sys, n, gapMs, seed = 5, opts = () => ({})) {
  const next = orderStream(seed);
  const placed = [];
  for (let i = 0; i < n; i++) clock.after(i * gapMs, () => placed.push({ ...sys.place(next(), opts(i)), at: clock.now() }));
  return placed;
}

// ---------------------------------------------------------------------------
// 1. One order, end to end
// ---------------------------------------------------------------------------
export function flowScenario() {
  const out = {};
  for (const flow of ['choreography', 'orchestration']) {
    const { clock, sys, store } = simSystem({ logs: true, flow });
    sys.place(LONDON, { correlationId: 'demo-1' });
    clock.run();
    const f = reconstructFlow(store.find('demo-1'), 'demo-1');
    const v = sys.view.get('ord-000001');
    out[flow] = {
      events: f.events, commands: f.commands, durationMs: f.durationMs, services: f.services, outcome: f.outcome, tree: f.tree,
      steps: f.steps.map((s) => ({ type: s.type, kind: s.kind, producer: s.producer, at: `${s.topic}/${s.partition}@${s.offset}`, orderVersion: s.orderVersion, causedBy: s.causationId, atMs: s.atMs, handledBy: s.handledBy })),
      view: { status: v.status, version: v.version, currency: v.currency, history: v.history },
    };
  }
  // A declined card: the compensation path, and a poison order that never finishes.
  const { clock, sys, store } = simSystem({ logs: true });
  let declined = null;
  for (let i = 0; !declined && i < 200; i++) {
    const { order } = sys.place({ ...LONDON, customerId: `c-${i}` }, { correlationId: `try-${i}` });
    if (hashKey(`pay:${order.orderId}`) % 1000 < 20) declined = `try-${i}`;
  }
  sys.place(LONDON, { correlationId: 'poison-1', poison: true });
  clock.run();
  const d = reconstructFlow(store.find(declined), declined);
  const p = reconstructFlow(store.find('poison-1'), 'poison-1');
  out.declined = { correlationId: declined, outcome: d.outcome, tree: d.tree };
  out.poison = { outcome: p.outcome, complete: p.complete, stuck: p.stuck, deadLettered: p.deadLettered.map((x) => ({ service: x.service, type: x.type, error: x.error })), failures: p.failures, tree: p.tree };
  return out;
}

// ---------------------------------------------------------------------------
// 2. Event notification vs event-carried state transfer vs event sourcing
// ---------------------------------------------------------------------------
/** Event sourcing: the order's state is a left fold over its own events. */
export function foldOrder(events) {
  return events.reduce((s, e) => ({ status: STATUS[e.type] ?? s.status, version: Math.max(s.version, e.orderVersion), courierId: e.data?.courierId ?? s.courierId }), { status: null, version: 0, courierId: null });
}

export function eventStylesScenario() {
  const styles = [];
  for (const style of ['notification', 'state']) {
    const { clock, sys } = simSystem({ style });
    placeMany(clock, sys, 300, 12, 9);
    clock.run();
    const pub = sys.published();
    const normal = { orders: 300, bytesPerEvent: Math.round(pub.bytes / pub.events), callbacksPerOrder: r2(sys.callbacksMade() / 300) };
    // The order service's read API goes down for 10 s while 200 more orders arrive.
    sys.services.order.readApiDown = true;
    const t0 = clock.now();
    const batch = placeMany(clock, sys, 200, 25, 10);
    clock.run(t0 + 10_000);
    const done = () => batch.filter((b) => ['DELIVERED', 'CANCELLED'].includes(sys.view.get(b.order.orderId)?.status)).length;
    const duringOutage = done();
    sys.services.order.readApiDown = false;
    clock.run();
    const flows = batch.map((b) => sys.view.orders.get(b.order.orderId)).filter(Boolean).map((o) => o.updatedTs - o.placedTs);
    styles.push({
      style, ...normal, outage: { orders: batch.length, completedWhileDown: duringOutage, completedAfter: done(), apiFailures: sys.services.order.stats.apiFailures, slowestFlowMs: r2(Math.max(...flows)) },
    });
  }
  // What each consumer depends on: OrderPlaced fields (state) or the order API (notification).
  const registry = catalogueRegistry('state');
  const coupling = Object.entries(READS).filter(([, r]) => r.OrderPlaced).map(([consumer, r]) => ({
    consumer, readsVersion: r.OrderPlaced, fieldsFromEvent: Object.keys(registry.schema('OrderPlaced', r.OrderPlaced).fields).length,
  }));
  // Event sourcing: rebuild one order from its own events and compare with the view.
  const { clock, sys } = simSystem();
  sys.place(LONDON);
  clock.run();
  const own = [];
  for (const t of ['orders', 'payments', 'kitchen', 'dispatch']) {
    const p = partitionFor('ord-000001', sys.bus.partitionCount(t));
    for (const r of sys.bus.read(t, p, 0, Infinity)) if (r.key === 'ord-000001') own.push(r.event);
  }
  own.sort((a, b) => a.orderVersion - b.orderVersion);
  const folded = foldOrder(own);
  const v = sys.view.get('ord-000001');
  return {
    styles, coupling,
    eventSourcing: { events: own.map((e) => e.type), folded, matchesView: folded.status === v.status && folded.version === v.version && folded.courierId === v.courierId },
  };
}

// ---------------------------------------------------------------------------
// 3. Schema evolution
// ---------------------------------------------------------------------------
export function schemaEvolutionScenario() {
  const changes = [
    ['v1 -> v2: add currency (default EUR) and promoCode (optional)', [ORDER_PLACED.v1], ORDER_PLACED.v2],
    ['v2 -> v3: add totalCents (default null)', [ORDER_PLACED.v1, ORDER_PLACED.v2], ORDER_PLACED.v3],
    ['v3: rename total to required totalCents', [ORDER_PLACED.v1, ORDER_PLACED.v2], ORDER_PLACED.v3Breaking],
    ['v3: items becomes a string', [ORDER_PLACED.v1, ORDER_PLACED.v2], ORDER_PLACED.itemsAsString],
    ['v3: add required deliveryWindow, no default', [ORDER_PLACED.v2], { fields: { ...ORDER_PLACED.v2.fields, deliveryWindow: { type: 'string', required: true } } }],
    ['v3: drop optional promoCode', [ORDER_PLACED.v2], { fields: Object.fromEntries(Object.entries(ORDER_PLACED.v2.fields).filter(([k]) => k !== 'promoCode')) }],
  ];
  const compatibility = changes.map(([change, prev, next]) => ({
    change,
    ...Object.fromEntries(['BACKWARD', 'FORWARD', 'FULL_TRANSITIVE'].map((m) => [m, checkCompatibility(prev, next, m).compatible])),
    problems: checkCompatibility(prev, next, 'FULL_TRANSITIVE').problems,
  }));

  // The registry at deploy time.
  const reg = new SchemaRegistry({ defaultMode: 'FULL_TRANSITIVE' });
  const deploys = [];
  for (const [label, schema] of [['v1', ORDER_PLACED.v1], ['v2', ORDER_PLACED.v2], ['breaking v3 (total -> totalCents)', ORDER_PLACED.v3Breaking], ['v3 (adds totalCents)', ORDER_PLACED.v3]]) {
    try {
      deploys.push({ schema: label, registered: true, version: reg.register('OrderPlaced', schema) });
    } catch (err) {
      deploys.push({ schema: label, registered: false, problems: err.problems });
    }
  }
  const producerCheck = reg.validate('OrderPlaced', 3, { orderId: 'ord-1', customerId: 'c', restaurantId: 'r', city: 'Paris', items: [], totalCents: 1200 });

  // Upcasting a v1 London order for a reader built on v3.
  const registry = catalogueRegistry('state');
  const v1 = makeEvent({ id: 'e1', type: 'OrderPlaced', version: 1, key: 'ord-1', orderVersion: 1, correlationId: 'c', data: { orderId: 'ord-1', customerId: 'c-1', restaurantId: 'r-1', city: 'London', items: [{ sku: 'a', qty: 1, price: 9.99 }], total: 9.99 } });
  const withUp = new EventReader({ registry, upcasters: catalogueUpcasters(), reads: { OrderPlaced: 3 } }).read(v1);
  const defaultsOnly = new EventReader({ registry, upcasters: null, reads: { OrderPlaced: 3 } }).read(v1);

  // A log holding v1, v2, v3 and one breaking event, read by every consumer.
  const samples = {
    v1: v1.data,
    v2: { ...v1.data, currency: 'GBP', promoCode: null },
    v3: { ...v1.data, currency: 'GBP', promoCode: null, totalCents: 999 },
    'v3 breaking': { orderId: 'ord-1', customerId: 'c-1', restaurantId: 'r-1', city: 'London', items: [{ sku: 'a', qty: 1, price: 9.99 }], currency: 'GBP', totalCents: 999 },
  };
  const matrix = Object.entries(READS).filter(([, r]) => r.OrderPlaced).map(([consumer, r]) => {
    const reader = new EventReader({ registry, upcasters: catalogueUpcasters(), reads: r });
    const row = { consumer, reads: `v${r.OrderPlaced}` };
    for (const [label, data] of Object.entries(samples)) {
      const version = label === 'v3 breaking' ? 3 : Number(label[1]);
      try {
        reader.read({ type: 'OrderPlaced', version, data });
        row[label] = version < r.OrderPlaced ? 'upcast' : version > r.OrderPlaced ? 'forward read' : 'as written';
      } catch (err) {
        row[label] = `fails: ${err.problems[0]}`;
      }
    }
    return row;
  });

  // An analytics hour with v1 events: value per currency with and without the upcaster.
  const next = orderStream(31);
  const events = Array.from({ length: 2000 }, (_, i) => {
    const o = next();
    const total = Math.round(o.items.reduce((s, it) => s + it.qty * it.price, 0) * 100) / 100;
    return makeEvent({ id: `e${i}`, type: 'OrderPlaced', version: 1, key: `ord-${i}`, orderVersion: 1, correlationId: `c${i}`, data: { orderId: `ord-${i}`, customerId: o.customerId, restaurantId: o.restaurantId, city: o.city, items: o.items, total } });
  });
  const value = (upcasters) => {
    const reader = new EventReader({ registry, upcasters, reads: { OrderPlaced: 3 } });
    const p = new AnalyticsProjection({ details: (e) => reader.read(e) });
    for (const e of events) p.apply(e);
    return p.snapshot().valueCents;
  };
  return {
    compatibility, deploys, producerCheck,
    upcast: { event: v1.data, withUpcaster: { currency: withUp.currency, totalCents: withUp.totalCents }, defaultsOnly: { currency: defaultsOnly.currency, totalCents: defaultsOnly.totalCents } },
    matrix,
    revenueFromV1: { orders: events.length, withUpcaster: value(catalogueUpcasters()), defaultsOnly: value(null) },
  };
}

// ---------------------------------------------------------------------------
// 4. Partitioning, ordering, duplicates and poison events
// ---------------------------------------------------------------------------
/** Inversions per key in a sequence of {key, seq}. */
function inversions(seq) {
  const last = new Map();
  let pairs = 0;
  const keys = new Set();
  for (const { key, n } of seq) {
    if ((last.get(key) ?? -1) > n) {
      pairs++;
      keys.add(key);
    } else last.set(key, n);
  }
  return { inverted: pairs, keys: keys.size };
}

export function orderingScenario() {
  // Partitioning: 15,000 orders on 8 partitions, keyed by order or by restaurant.
  const next = orderStream(77);
  const orders = Array.from({ length: 15_000 }, (_, i) => ({ orderId: `ord-${i.toString(36).padStart(6, '0')}`, ...next() }));
  const share = (keyOf) => {
    const counts = new Array(8).fill(0);
    for (const o of orders) counts[partitionFor(keyOf(o), 8)]++;
    const max = Math.max(...counts);
    return { counts, maxOverMean: r2(max / (orders.length / 8)) };
  };
  const top = new Map();
  for (const o of orders) top.set(o.restaurantId, (top.get(o.restaurantId) ?? 0) + 1);
  const hottest = [...top.entries()].sort((a, b) => b[1] - a[1])[0];
  const partitioning = { orders: orders.length, byOrder: share((o) => o.orderId), byRestaurant: share((o) => o.restaurantId), hottestRestaurant: { id: hottest[0], sharePct: r2((100 * hottest[1]) / orders.length) } };

  // Consumer group rebalancing: 8 partitions, members join and one leaves.
  const bus = new EventBus({ clock: new SimClock() });
  bus.createTopic('orders', 8);
  const g = bus.group('payment');
  g.subscribe(['orders']);
  const owners = () => Object.fromEntries(g.partitions().map((tp) => [tp.key, g.owner.get(tp.key)]));
  const rebalances = [];
  let before = owners();
  for (const [what, fn] of [['payment-1 joins', () => g.join('payment-1')], ['payment-2 joins', () => g.join('payment-2')], ['payment-3 and payment-4 join', () => { g.join('payment-3'); g.join('payment-4'); }],
    ['payment-2 dies (session timeout)', () => g.leave('payment-2')], ['10 members for 8 partitions', () => { for (let i = 5; i <= 11; i++) g.join(`payment-${i}`); }]]) {
    fn();
    const now = owners();
    const perMember = {};
    for (const m of g.members.keys()) perMember[m] = 0;
    for (const o of Object.values(now)) perMember[o]++;
    rebalances.push({ what, generation: g.generation, members: g.members.size, moved: Object.keys(now).filter((k) => now[k] !== before[k]).length, idle: Object.values(perMember).filter((n) => n === 0).length, perMember });
    before = now;
  }

  // Order per key holds inside a partition, not across partitions.
  const rand = mulberry32(3);
  const bus2 = new EventBus({ clock: new SimClock() });
  bus2.createTopic('t', 4);
  const seqOf = new Map();
  const published = [];
  for (let i = 0; i < 1000; i++) {
    const key = `k${Math.floor(rand() * 40)}`;
    const n = seqOf.get(key) ?? 0;
    seqOf.set(key, n + 1);
    bus2.publish('t', key, { key, n });
    published.push({ key, n, i });
  }
  const perPartition = [0, 1, 2, 3].map((p) => bus2.read('t', p, 0, Infinity).map((r) => r.event));
  const consumed = [0, 1, 2, 3].flatMap((p) => perPartition[p]); // one consumer per partition, read one after another
  const globalInversions = (() => {
    const pos = new Map(published.map((x) => [`${x.key}/${x.n}`, x.i]));
    let inv = 0;
    let maxPos = -1;
    for (const e of consumed) {
      const p = pos.get(`${e.key}/${e.n}`);
      if (p < maxPos) inv++;
      else maxPos = p;
    }
    return inv;
  })();
  const perKey = { events: 1000, keys: 40, partitions: 4, perKeyInversions: inversions(consumed).inverted, arrivedAfterALaterPublishedEvent: globalInversions };

  // Adding partitions while consumers are behind: keys move, per-key order breaks.
  const repartition = (() => {
    const clock = new SimClock();
    const b = new EventBus({ clock });
    b.createTopic('orders', 4);
    const grp = b.group('view');
    grp.subscribe(['orders']);
    const seen = [];
    const view = new OrderView({ clock, details: (e) => e.data });
    const naive = new NaiveView();
    const members = [];
    const addMembers = (n) => {
      for (let i = members.length; i < n; i++) {
        members.push(new ConsumerInstance({ bus: b, group: grp, id: `view-${i + 1}`, clock, costOf: () => 1, maxBatch: 10, handle: (e) => { seen.push({ key: e.key, n: e.orderVersion }); view.apply(e); naive.apply(e); } }).start());
      }
    };
    addMembers(4);
    for (const m of members) m.pause();
    const keys = Array.from({ length: 100 }, (_, i) => `ord-${i}`);
    const types = ['OrderPlaced', 'PaymentAuthorized', 'OrderAccepted', 'FoodReady', 'CourierAssigned', 'OrderDelivered'];
    const before4 = new Map(keys.map((k) => [k, partitionFor(k, 4)]));
    for (const k of keys) for (let s = 0; s < 3; s++) b.publish('orders', k, makeEvent({ id: `${k}-${s}`, type: types[s], key: k, orderVersion: s + 1, correlationId: k, data: { orderId: k } }));
    b.addPartitions('orders', 8);
    addMembers(8);
    const moved = keys.filter((k) => partitionFor(k, 8) !== before4.get(k)).length;
    for (const k of keys) for (let s = 3; s < 6; s++) b.publish('orders', k, makeEvent({ id: `${k}-${s}`, type: types[s], key: k, orderVersion: s + 1, correlationId: k, data: { orderId: k, courierId: 'x' } }));
    for (const m of members) m.resume();
    clock.run();
    const final = (v) => keys.filter((k) => v.get(k)?.status === 'DELIVERED').length;
    const inv = inversions(seen);
    return {
      keys: 100, keysMoved: moved, eventsOutOfOrder: inv.inverted, keysOutOfOrder: inv.keys,
      naiveRegressions: naive.stats.regressions, naiveDelivered: final(naive), viewParked: view.stats.parked, viewDelivered: final(view),
    };
  })();

  // Two topics: the view gets FoodReady before PaymentAuthorized, and a duplicate.
  const arrivals = [['OrderPlaced', 1], ['OrderAccepted', 3], ['FoodReady', 4], ['PaymentAuthorized', 2], ['PaymentAuthorized', 2], ['OrderDelivered', 6], ['CourierAssigned', 5]];
  const clock = new SimClock();
  const view = new OrderView({ clock, details: (e) => e.data });
  const naive = new NaiveView();
  const crossTopic = arrivals.map(([type, v]) => {
    const e = makeEvent({ id: `x-${type}`, type, key: 'ord-9', orderVersion: v, correlationId: 'f', data: { orderId: 'ord-9', customerId: 'c' } });
    const result = view.apply(e);
    naive.apply(e);
    return { arrives: type, orderVersion: v, versionCheck: result, viewStatus: view.get('ord-9').status, naiveStatus: naive.get('ord-9').status };
  });

  // Idempotent consumers: the same batch delivered twice (crash before commit).
  const { clock: c2, sys } = simSystem();
  placeMany(c2, sys, 50, 10, 12);
  c2.run();
  const replayBatch = [];
  for (const t of ['orders', 'payments']) for (let p = 0; p < 8; p++) replayBatch.push(...sys.bus.read(t, p, 0, 5).map((r) => r.event));
  const chargesBefore = sys.services.payment.stats.authorized + sys.services.payment.stats.declined;
  const valueBefore = sys.analytics.snapshot().valueCents;
  const naiveAnalytics = new AnalyticsProjection({ details: (e) => sys.readers.analytics.read(e), dedupe: false });
  for (let p = 0; p < 8; p++) for (const r of sys.bus.read('orders', p, 0, Infinity)) naiveAnalytics.apply(r.event);
  for (const e of replayBatch) {
    sys.services.payment.handle(e);
    sys.analytics.apply(e);
    naiveAnalytics.apply(e);
  }
  const idempotency = {
    redelivered: replayBatch.length, charges: { before: chargesBefore, after: sys.services.payment.stats.authorized + sys.services.payment.stats.declined },
    analyticsValue: { before: valueBefore, afterDedupe: sys.analytics.snapshot().valueCents, afterNaive: naiveAnalytics.snapshot().valueCents },
  };

  // A poison event in a partition: with and without a dead-letter queue.
  const poison = [true, false].map((dlq) => {
    const ck = new SimClock();
    const b = new EventBus({ clock: ck });
    b.createTopic('orders', 1);
    const grp = b.group('kitchen');
    grp.subscribe(['orders']);
    let handled = 0;
    new ConsumerInstance({
      bus: b, group: grp, id: 'kitchen-1', clock: ck, costOf: () => 1, maxBatch: 10, dlq, retry: { baseMs: 50, capMs: 2000, maxAttempts: 3 }, rand: mulberry32(1),
      handle: (e) => {
        if (e.data.items === null) throw new Error('items is null');
        handled++;
      },
    }).start();
    for (let i = 0; i < 100; i++) b.publish('orders', `ord-${i}`, makeEvent({ id: `e${i}`, type: 'OrderPlaced', key: `ord-${i}`, orderVersion: 1, correlationId: `c${i}`, data: { orderId: `ord-${i}`, items: i === 10 ? null : [] } }));
    ck.run(10_000);
    return { dlq, handled, lagAfter10s: grp.lag(), deadLettered: b.topics.has('orders.dlq') ? b.endOffset('orders.dlq', 0) : 0 };
  });

  return { partitioning, rebalances, perKey, repartition, crossTopic, idempotency, poison };
}

// ---------------------------------------------------------------------------
// 5. Eventual consistency in the UI
// ---------------------------------------------------------------------------
/** Read your own write: the client reads its order this long after the POST, and waits at most this long. */
export const RYOW = Object.freeze({ readAfterMs: 50, waitMs: 200 });

export function consistencyScenario() {
  const delays = [0, 10, 50, 200, 1000];
  const cases = [['view keeping up', 1], ['view 8x slower (falling behind)', 8]];
  const rows = cases.map(([name, slow]) => {
    // OrderPlaced is published when the POST is answered, so its view lag is how long the order is invisible.
    const lagOf = new Map();
    const { clock, sys } = simSystem({ onViewApplied: (e, lagMs) => { if (e.type === 'OrderPlaced') lagOf.set(e.key, lagMs); } });
    for (const c of sys.consumers.view) c.slowFactor = slow;
    const placed = placeMany(clock, sys, 600, 6, 21);
    clock.run();
    const lags = placed.map((p) => lagOf.get(p.order.orderId));
    const pct = (n) => r2((100 * n) / lags.length);
    const foundAfter = Object.fromEntries(delays.map((d) => [`${d}ms`, pct(lags.filter((l) => l <= d).length)]));
    // Without a token, a read RYOW.readAfterMs after the POST finds nothing when the view is behind.
    // With X-Min-Version the server waits up to RYOW.waitMs for the view, then answers from the write model.
    // These shares are worked out from the measured lags; the HTTP path itself is tested in tests/integration/http.test.js.
    const t = RYOW.readAfterMs;
    const served = {
      readModelPct: pct(lags.filter((l) => l <= t).length),
      afterWaitPct: pct(lags.filter((l) => l > t && l <= t + RYOW.waitMs).length),
      writeModelPct: pct(lags.filter((l) => l > t + RYOW.waitMs).length),
    };
    const waits = lags.map((l) => Math.min(Math.max(0, l - t), RYOW.waitMs));
    return {
      view: name, orders: placed.length, placedLagP50Ms: r2(percentile(lags, 50)), placedLagP99Ms: r2(percentile(lags, 99)), placedLagMaxMs: r2(Math.max(...lags)),
      foundAfter, withoutToken: { notFoundPct: pct(lags.filter((l) => l > t).length) }, withToken: { notFoundPct: 0, ...served, waitP99Ms: r2(percentile(waits, 99)) },
    };
  });
  // The flow as the read model shows it: how long after each event it becomes visible.
  const { clock, sys } = simSystem();
  sys.place(LONDON);
  clock.run();
  return { ...RYOW, delaysMs: delays, rows, oneOrder: sys.view.get('ord-000001').history };
}

// ---------------------------------------------------------------------------
// 6. Choreography vs orchestration, and the event soup
// ---------------------------------------------------------------------------
export function choreographyScenario() {
  const rows = [];
  for (const flow of ['choreography', 'orchestration']) {
    const { clock, sys, store } = simSystem({ flow, logs: true });
    const placed = placeMany(clock, sys, 500, 12, 33);
    clock.run();
    const flows = placed.map((p) => reconstructFlow(store.find(p.event.correlationId), p.event.correlationId));
    const edges = new Set();
    for (const f of flows) for (const s of f.steps) for (const h of s.handledBy) if (!['view', 'analytics'].includes(h)) edges.add(`${s.producer} -> ${h}`);
    const subs = subscriptions(flow, 'state');
    const triggerOf = flow === 'choreography'
      ? { payment: 'OrderPlaced', kitchen: 'PaymentAuthorized', dispatch: 'FoodReady', order: 'PaymentFailed' }
      : { orchestrator: 'OrderPlaced, PaymentAuthorized, PaymentFailed, FoodReady', payment: 'AuthorizePayment', kitchen: 'PrepareFood', dispatch: 'AssignCourier', order: 'CancelOrder' };
    const durations = flows.filter((f) => f.outcome === 'DELIVERED').map((f) => f.durationMs);
    const pub = sys.published();
    rows.push({
      flow, orders: 500, messagesPerOrder: r2((pub.events + pub.commands) / 500), p50Ms: r2(percentile(durations, 50)), p99Ms: r2(percentile(durations, 99)),
      subscriptions: Object.values(subs).reduce((a, t) => a + t.length, 0), serviceEdges: [...edges].sort(),
      whoKnowsTheNextStep: triggerOf,
      // Insert a fraud check before the payment: who must change? (Written down, not run.) Its events keep the
      // order version (step 0, like a command), or the order view would wait for ever for a version it does not know.
      addFraudCheck: flow === 'choreography'
        ? { change: ['payment (listen to FraudCleared instead of OrderPlaced)', 'order (also cancel on FraudRejected)'], add: ['fraud (listen to OrderPlaced)'] }
        : { change: ['orchestrator (one new step)'], add: ['fraud (listen to CheckFraud commands)'] },
      whereIsMyOrder: flow === 'choreography' ? 'rebuild the flow from logs (GET /flows/{correlationId})' : `the orchestrator's state: ${sys.services.orchestrator.flows.get('ord-000001').step}`,
    });
  }
  return { rows };
}

/** The capacity plan (not a worked example, but golden too). */
export const capacityScenario = () => capacityPlan();

/** name -> function, for the golden files. */
export const SCENARIOS = {
  flow: flowScenario,
  event_styles: eventStylesScenario,
  schema_evolution: schemaEvolutionScenario,
  ordering: orderingScenario,
  consistency: consistencyScenario,
  choreography: choreographyScenario,
  capacity: capacityScenario,
};
