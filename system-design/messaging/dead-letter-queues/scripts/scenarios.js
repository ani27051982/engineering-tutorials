/**
 * The worked examples. Each runs the real code on a virtual clock and
 * returns plain JSON, written to tests/regression/golden/<name>.json by
 * `make golden` and compared byte for byte by `make test`.
 *
 *   classification   one order per failure class, and the route each takes
 *   visibility       visibility timeout and maxReceiveCount (the SQS shape)
 *   ordering         head-of-line blocking, retry topics, the parking lot, a crash
 *   backoff          1,000 clients retrying into a recovering service, per jitter
 *   redrive          the envelope, inspect, fix-and-replay, rate limits, dedupe
 *   storm            DLQ storm alert and breaker, size and age limits, partitions
 *   capacity         the capacity plan
 *
 * Author: Animesh Kumar Dubey
 */

import { backoffMs } from '../src/backoff.js';
import { hashKey } from '../src/broker.js';
import { capacityPlan } from '../src/capacity.js';
import { mulberry32, SimClock } from '../src/clock.js';
import { orderEvents, WAREHOUSES } from '../src/messages.js';
import { percentile } from '../src/metrics.js';
import { createPipeline } from '../src/pipeline.js';
import { RedriveJob } from '../src/redrive.js';
import { runSim, WORKLOAD } from '../src/simulation.js';
import { runConsumers, VisibilityQueue } from '../src/visibility.js';

const S = 1000;
const r1 = (x) => Math.round(x * 10) / 10;
const r2 = (x) => Math.round(x * 100) / 100;
const sec = (ms) => r2(ms / S);

/** A pipeline on a virtual clock that records every terminal outcome. */
function world(options = {}) {
  const clock = new SimClock();
  const log = [];
  const p = createPipeline({
    clock, rand: mulberry32(7), partitions: 4, ...options,
    onTerminal: (rec, outcome, kind, where, err) => log.push({ rec, outcome, kind, where, err, at: clock.now() }),
  }).start();
  return { clock, p, log, run: (untilMs) => clock.run(untilMs) };
}

/** The route of a record: where it failed, then where it ended. */
function route(entry) {
  if (entry.where === 'parking') return ['orders', 'parked', 'released'];
  return [...(entry.rec.headers.attempts ?? []).map((a) => a.where), entry.where];
}

// ---------------------------------------------------------------------------
// 1. classification
// ---------------------------------------------------------------------------

/** One order per failure class, through the retry-topic pipeline with parking. */
export function classificationScenario() {
  let slowOnce = true;
  const { clock, p, log, run } = world({
    downstreamOptions: {
      slowWhen: (req) => {
        if (req.orderId !== 'ord-timeout' || req.seq !== 1 || !slowOnce) return false;
        slowOnce = false;
        return true;
      },
      slowMs: 3_000,
    },
  });
  p.setBug(1, (rec) => rec.key === 'ord-bug' && rec.value.seq === 1);
  const cases = [
    ['ord-good', 'w-0', 'valid, downstream healthy'],
    ['ord-poison', 'w-1', 'OrderCreated sent with qty instead of quantity (bad producer build)'],
    ['ord-transient', 'w-5', 'warehouse w-5 answers 503 for the first 20 s'],
    ['ord-timeout', 'w-2', 'first call takes 3 s against a 1 s timeout (the effect still happens)'],
    ['ord-oos', 'w-4', 'an item is out of stock'],
    ['ord-bug', 'w-6', 'the new code throws a TypeError on this OrderCreated'],
    ['ord-exhausted', 'w-7', 'warehouse w-7 answers 503 for 20 minutes'],
  ];
  p.downstream.setWarehouseDown('w-5', true);
  p.downstream.setWarehouseDown('w-7', true);
  clock.after(20 * S, () => p.downstream.setWarehouseDown('w-5', false));
  clock.after(1_200 * S, () => p.downstream.setWarehouseDown('w-7', false));
  for (const [id, warehouse] of cases) {
    const events = orderEvents(id, { warehouse, items: [{ sku: id === 'ord-oos' ? 'sku-oos' : 'sku-1', quantity: 1 }] });
    if (id === 'ord-poison') events[0].items = [{ sku: 'sku-1', qty: 1 }];
    events.forEach((e, i) => clock.after(i * S, () => p.publish(e, { requestId: `req-${id.slice(4)}-${e.seq}` })));
  }
  run(1_000 * S);
  const orders = cases.map(([id, warehouse, what]) => {
    const events = [1, 2, 3].map((seq) => {
      const t = log.find((x) => x.rec.key === id && x.rec.value.seq === seq);
      if (!t) {
        const h = p.holds.get(id);
        return { seq, route: ['orders', 'parked'], outcome: 'parked', atSec: null, behind: h ? `${h.state} ${h.dlqId ?? h.headId}` : null };
      }
      const failures = (t.rec.headers.attempts ?? []).map((a) => a.class);
      if (t.err) failures.push(t.err.name === 'BusinessError' ? `${t.err.name} ${t.err.code}` : t.err.name);
      return { seq, route: route(t), outcome: t.outcome, kind: t.kind ?? (failures.length > 0 ? 'transient' : null), failures, atSec: sec(t.at) };
    });
    return { order: id, warehouse, what, events };
  });
  const dlq = p.dlq.list({}).entries.map((e) => ({ dlqId: e.dlqId, key: e.key, kind: e.error.kind, class: e.error.class, attempts: e.attempts.length, stackHash: e.error.stackHash, parkedBehind: p.describe(e).parkedBehind }));
  return {
    orders,
    dlq,
    rejectedTopic: p.broker.size('orders.rejected'),
    downstream: { calls: p.downstream.stats.calls, duplicatesAbsorbed: p.downstream.stats.duplicates, outOfOrder: p.downstream.stats.outOfOrder },
    retried: p.stats.retried,
  };
}

// ---------------------------------------------------------------------------
// 2. visibility timeout and maxReceiveCount
// ---------------------------------------------------------------------------

function visibilityCase({ name, visibilityS, workS, maxReceiveCount, heartbeatS = null, poison = false, releaseOnFailure = false, messages, consumers }) {
  const clock = new SimClock();
  const queue = new VisibilityQueue({ clock, visibilityTimeoutMs: visibilityS * S, maxReceiveCount });
  for (let i = 1; i <= messages; i++) queue.send(`m-${i}`, { poison: poison && i === 1 });
  let lastAt = 0;
  const del = queue.delete.bind(queue);
  queue.delete = (id, receipt) => {
    const ok = del(id, receipt);
    if (ok) lastAt = clock.now();
    return ok;
  };
  const { effects } = runConsumers({ clock, queue, consumers, work: (b) => (b.poison ? new Error('schema: quantity required') : workS * S), heartbeatMs: heartbeatS ? heartbeatS * S : null, releaseOnFailure, untilMs: 900 * S });
  clock.run(900 * S);
  let total = 0;
  let dup = 0;
  for (const n of effects.values()) {
    total += n;
    dup += n - 1;
  }
  const goodDlq = queue.dlq.filter((m) => !m.body.poison);
  return {
    case: name, visibilityS, workS, maxReceiveCount, heartbeatS, consumers, messages,
    receives: queue.stats.receives, deleted: queue.stats.deletes, staleDeletes: queue.stats.staleDeletes,
    effects: total, duplicateEffects: dup, deadLettered: queue.stats.deadLettered, goodMessagesDeadLettered: goodDlq.length,
    firstDeadLetterAtSec: queue.dlq.length > 0 ? sec(queue.dlq[0].movedAt) : null,
    lastDeleteAtSec: lastAt > 0 ? sec(lastAt) : null,
  };
}

export function visibilityScenario() {
  return {
    rows: [
      visibilityCase({ name: 'work 45 s, visibility 30 s', visibilityS: 30, workS: 45, maxReceiveCount: 3, messages: 2, consumers: 4 }),
      visibilityCase({ name: 'work 45 s, visibility 30 s, heartbeat every 10 s', visibilityS: 30, workS: 45, maxReceiveCount: 3, heartbeatS: 10, messages: 2, consumers: 4 }),
      visibilityCase({ name: 'work 45 s, visibility 60 s', visibilityS: 60, workS: 45, maxReceiveCount: 3, messages: 2, consumers: 4 }),
      visibilityCase({ name: 'poison, visibility 30 s, maxReceiveCount 5', visibilityS: 30, workS: 2, maxReceiveCount: 5, poison: true, messages: 10, consumers: 2 }),
      visibilityCase({ name: 'poison, released at once on failure', visibilityS: 30, workS: 2, maxReceiveCount: 5, poison: true, releaseOnFailure: true, messages: 10, consumers: 2 }),
    ],
  };
}

// ---------------------------------------------------------------------------
// 3. ordering: head-of-line blocking, retry topics, the parking lot, a crash
// ---------------------------------------------------------------------------

function orderingCase(name, options, { crashAtS = null } = {}) {
  let clockRef = null;
  const { clock, p, log, run } = world({
    partitions: 1, members: crashAtS === null ? 1 : 2, ...options,
    // Order A's OrderCreated gets 503 for the first 20 s; its later events and every other order are fine.
    downstreamOptions: { failWhen: (req) => req.orderId === 'ord-a' && req.seq === 1 && clockRef.now() < 20 * S },
  });
  clockRef = clock;
  const others = [];
  for (let i = 0; i < 31; i++) {
    const id = i === 0 ? 'ord-a' : `ord-o${i}`;
    if (i > 0) others.push(id);
    orderEvents(id).forEach((e, k) => clock.after(i * 300 + k * 1_000, () => p.publish(e)));
  }
  if (crashAtS !== null) clock.after(crashAtS * S, () => p.crashMember('main-1'));
  run(200 * S);
  const a = log.filter((x) => x.rec.key === 'ord-a').map((x) => ({ seq: x.rec.value.seq, outcome: x.outcome, atSec: sec(x.at), via: x.where }));
  const lat = log.filter((x) => others.includes(x.rec.key) && x.outcome === 'done').map((x) => x.at - x.rec.headers['published-at']);
  const order = p.downstream.order('ord-a');
  return {
    strategy: name,
    otherOrdersP50Ms: r1(percentile(lat, 50)), otherOrdersMaxMs: r1(Math.max(...lat)), otherEventsDone: lat.length,
    orderA: a, orderAStatus: order?.status ?? null, orderALastSeq: order?.lastSeq ?? 0,
    outOfOrder: p.downstream.stats.outOfOrder, staleOverwrites: p.downstream.stats.staleOverwrites,
    parked: p.stats.parked, lostParked: p.stats.lostParked, partitionCalls: p.downstream.stats.calls,
  };
}

function poisonAtHead(name, options) {
  const { clock, p, log, run } = world({ partitions: 1, ...options });
  const bad = orderEvents('ord-bad')[0];
  bad.items = [{ sku: 'sku-1', qty: 1 }];
  clock.after(0, () => p.publish(bad));
  for (let i = 1; i <= 50; i++) clock.after(10 + i, () => p.publish(orderEvents(`ord-g${i}`)[0]));
  run(60 * S);
  const lat = log.filter((x) => x.rec.key !== 'ord-bad').map((x) => x.at - x.rec.headers['published-at']);
  const head = log.find((x) => x.rec.key === 'ord-bad');
  return { strategy: name, poisonAttempts: head ? (p.dlq.list({ status: 'any' }).entries[0]?.attempts.length ?? 0) : 0, poisonDeadLetteredAtMs: head ? r1(head.at) : null, goodP50Ms: r1(percentile(lat, 50)), goodMaxMs: r1(Math.max(...lat)) };
}

export function orderingScenario() {
  const inPlace = { maxAttempts: 10, baseMs: 1_000, capMs: 8_000, jitter: 'equal' };
  return {
    setup: 'one partition; order A and 30 other orders, 3 events each (1 s apart), a new order every 300 ms; the downstream answers 503 to order A\'s OrderCreated for the first 20 s',
    rows: [
      orderingCase('in place, 10 attempts, backoff 1 s to 8 s', { strategy: 'in-place', inPlace }),
      orderingCase('retry topics, no parking lot', { strategy: 'retry-topics', parking: false }),
      orderingCase('retry topics + parking lot', { strategy: 'retry-topics', parking: true }),
      orderingCase('parking lot in memory, owner crashes at 30 s', { strategy: 'retry-topics', parking: true, durableHolds: false }, { crashAtS: 30 }),
      orderingCase('parking lot outside the consumer, owner crashes at 30 s', { strategy: 'retry-topics', parking: true, durableHolds: true }, { crashAtS: 30 }),
    ],
    poisonAtHead: [
      poisonAtHead('naive: retry the poison in place (4 attempts)', { strategy: 'in-place', classifyErrors: false, inPlace: { maxAttempts: 4, baseMs: 1_000, capMs: 8_000, jitter: 'equal' } }),
      poisonAtHead('classified: poison to the DLQ at once', { strategy: 'retry-topics' }),
    ],
  };
}

// ---------------------------------------------------------------------------
// 4. backoff and jitter
// ---------------------------------------------------------------------------

function backoffCase(name, policy, { clients = 1_000, recoverAtMs = 10_000, capacityPer100ms = 50, maxAttempts = 30 } = {}) {
  const clock = new SimClock();
  const rand = mulberry32(42);
  const slots = new Map();
  let calls = 0;
  let overloaded = 0;
  let peak = 0;
  const finished = [];
  let gaveUp = 0;
  const attempt = (n, previous) => {
    calls++;
    const slot = Math.floor(clock.now() / 100);
    const inSlot = (slots.get(slot) ?? 0) + 1;
    slots.set(slot, inSlot);
    if (clock.now() >= recoverAtMs) peak = Math.max(peak, inSlot);
    let ok = clock.now() >= recoverAtMs;
    if (ok && inSlot > capacityPer100ms) {
      ok = false;
      overloaded++;
    }
    if (ok) {
      finished.push(clock.now());
      return;
    }
    if (n >= maxAttempts) {
      gaveUp++;
      return;
    }
    const d = backoffMs(n, policy, rand, previous);
    clock.after(d, () => attempt(n + 1, d));
  };
  for (let i = 0; i < clients; i++) clock.after(rand() * 100, () => attempt(1, policy.baseMs));
  clock.run();
  return {
    policy: name, calls, callsPerClient: r2(calls / clients), peakPer100msAfterRecovery: peak, overloaded, succeeded: finished.length, gaveUp,
    p50DoneSec: sec(percentile(finished, 50)), p99DoneSec: sec(percentile(finished, 99)),
  };
}

export function backoffScenario() {
  const base = { baseMs: 100, capMs: 10_000 };
  return {
    setup: '1,000 clients fail at t = 0; the service is down until 10 s, then serves 50 calls per 100 ms (500/s); base 100 ms, cap 10 s, 30 attempts at most',
    rows: [
      backoffCase('fixed 1 s, no backoff', { baseMs: 1_000, capMs: 1_000, jitter: 'none' }),
      backoffCase('exponential, no jitter', { ...base, jitter: 'none' }),
      backoffCase('exponential, full jitter', { ...base, jitter: 'full' }),
      backoffCase('exponential, equal jitter', { ...base, jitter: 'equal' }),
      backoffCase('decorrelated jitter', { ...base, jitter: 'decorrelated' }),
    ],
    tiers: [
      { tier: 'orders.retry.5s', delaySec: 5, cumulativeSec: 5 },
      { tier: 'orders.retry.1m', delaySec: 60, cumulativeSec: 65 },
      { tier: 'orders.retry.10m', delaySec: 600, cumulativeSec: 665 },
    ],
  };
}

// ---------------------------------------------------------------------------
// 5. redrive
// ---------------------------------------------------------------------------

/** Live traffic at 400 messages/s, 2,000 poison orders at 5 s, a redrive at 30 s. */
export function redriveWorld(rate) {
  const clock = new SimClock();
  const rand = mulberry32(11);
  const liveLatencies = [];
  let lastReplayAt = 0;
  const p = createPipeline({
    clock, rand: mulberry32(12), partitions: 8, downstreamOptions: { capacityPerSec: 800 },
    onTerminal: (rec, outcome) => {
      const t = clock.now();
      if (rec.headers['redrive-of'] || rec.headers.producer === 'order-service v1.8 (bad build)') {
        if (t >= 30 * S && outcome === 'done') lastReplayAt = Math.max(lastReplayAt, t);
        return;
      }
      const at = rec.headers['published-at'];
      if (outcome === 'done' && at >= 30 * S && at < 90 * S) liveLatencies.push(t - at);
    },
  }).start();
  let n = 0;
  const emit = (poison) => {
    const id = `ord-${(++n).toString(36)}`;
    const ev = orderEvents(id, { warehouse: WAREHOUSES[n % 8] });
    if (poison) ev[0].items = [{ sku: 'sku-1', qty: 2 }];
    const producer = poison ? 'order-service v1.8 (bad build)' : 'order-service';
    ev.forEach((e, k) => clock.after(k * (500 + rand() * 1_500), () => p.publish(e, { producer })));
  };
  const live = () => {
    if (clock.now() >= 90 * S) return;
    emit(false);
    clock.after((-Math.log(1 - rand()) * 3 * S) / 400, live);
  };
  clock.after(0, live);
  for (let i = 0; i < 2_000; i++) clock.after(5 * S + i * 2.5, () => emit(true));
  return { clock, p, liveLatencies, lastReplayAt: () => lastReplayAt };
}

function envelopeView(e) {
  return JSON.parse(JSON.stringify({ ...e, consumer: e.consumer }));
}

export function redriveScenario() {
  // Inspect: what the DLQ looks like before anyone replays anything.
  const first = redriveWorld(50);
  first.clock.run(30 * S);
  const p0 = first.p;
  const envelope = envelopeView(p0.dlq.list({}).entries[0]);
  const summary = p0.dlq.summary();
  const schemaErrors = p0.dlq.list({ errorClass: 'SchemaError' }).total;
  const dry = (fix) => {
    const j = new RedriveJob({ pipeline: p0, fix, dryRun: true, ratePerSec: Infinity, filter: { errorClass: 'SchemaError' } }).start();
    first.clock.run(first.clock.now() + 1);
    const s = j.summary();
    return { fix, wouldReplay: s.wouldReplay, stillInvalid: s.stillInvalid };
  };
  const dryRuns = [dry(null), dry('rename-qty-to-quantity')];

  // Fix-and-replay at three rates, on the same world.
  const rates = [Infinity, 200, 50].map((rate) => {
    const w = redriveWorld(rate);
    w.clock.run(30 * S);
    const before = { overloaded: w.p.downstream.stats.overloaded, retried: w.p.stats.retried['5s'] };
    const job = new RedriveJob({ pipeline: w.p, fix: 'rename-qty-to-quantity', ratePerSec: rate, workers: 2, filter: { errorClass: 'SchemaError' } }).start();
    w.clock.run(900 * S);
    const s = job.summary();
    return {
      rate: rate === Infinity ? 'unlimited' : rate,
      replayed: s.replayed, succeeded: s.outcomes.succeeded, failedAgain: s.outcomes.failedAgain, stillRetrying: s.outcomes.retrying + s.outcomes.published,
      replayDoneAfterSec: r1((w.lastReplayAt() - 30 * S) / S),
      overloaded503: w.p.downstream.stats.overloaded - before.overloaded,
      liveSentToRetry: w.p.stats.retried['5s'] - before.retried,
      liveP50Ms: r1(percentile(w.liveLatencies, 50)), liveP99Ms: r1(percentile(w.liveLatencies, 99)),
      parkedReleased: w.p.stats.released, dlqDepthAfter: w.p.dlq.depth,
      liveDeadLettered: w.p.dlq.list({}, { limit: 1e9 }).entries.filter((e) => e.redrives === 0).length, heldKeysAfter: w.p.heldKeys,
    };
  });

  return { envelope, summary, schemaErrors, dryRuns, rates, dedupe: dedupeCases() };
}

function dedupeCases() {
  // (a) A producer retry wrote the same bad message twice. With the parking
  // lot the consumer sees the twin while the key is held and skips it; without
  // it both copies reach the DLQ and the redrive job dedupes them.
  const producerDuplicate = [true, false].map((parking) => {
    const a = world({ parking });
    const bad = orderEvents('ord-twice')[0];
    bad.items = [{ sku: 'sku-1', qty: 1 }];
    a.p.publish(bad, { messageId: 'msg-twice' });
    a.p.publish(bad, { messageId: 'msg-twice' });
    a.run(10 * S);
    const entries = a.p.dlq.depth;
    const ja = new RedriveJob({ pipeline: a.p, fix: 'rename-qty-to-quantity', ratePerSec: 100 }).start();
    a.run(20 * S);
    const sa = ja.summary();
    return { parking, copiesPublished: 2, skippedByConsumer: a.p.stats.redeliveries, dlqEntries: entries, replayed: sa.replayed, dedupedByRedrive: sa.deduped, effectsApplied: a.p.downstream.stats.effects };
  });

  // (b) Timeouts whose effect happened anyway, dead-lettered (no tiers), then replayed.
  const ambiguous = (idempotent) => {
    const b = world({ tiers: [], downstreamOptions: { idempotent, slowWhen: (req) => req.type === 'OrderShipped', slowMs: 3_000 } });
    for (let i = 0; i < 5; i++) orderEvents(`ord-slow${i}`).forEach((e, k) => b.clock.after(k * 100, () => b.p.publish(e)));
    b.run(10 * S);
    const dl = b.p.dlq.depth;
    b.p.downstream.slowWhen = () => false;
    new RedriveJob({ pipeline: b.p, ratePerSec: 100 }).start();
    b.run(20 * S);
    return { idempotent, deadLettered: dl, replayed: dl, duplicatesAbsorbed: b.p.downstream.stats.duplicates, doubleShipments: b.p.downstream.stats.doubleShipments };
  };

  // (c) A redrive worker crashes between two commits.
  const c = world({ partitions: 8 });
  for (let i = 0; i < 1_000; i++) {
    const e = orderEvents(`ord-c${i.toString(36)}`, { warehouse: WAREHOUSES[i % 8] })[0];
    e.items = [{ sku: 'sku-1', qty: 1 }];
    c.clock.after(i, () => c.p.publish(e));
  }
  c.run(5 * S);
  const jc = new RedriveJob({ pipeline: c.p, fix: 'rename-qty-to-quantity', ratePerSec: 200, workers: 3, commitEvery: 50 }).start();
  // The downstream is down from 2 s to 8 s, so the replays w2 sent just
  // before it died are still in the retry tier (not yet replayed) when the
  // new owner reads those entries again.
  c.clock.after(2 * S, () => c.p.downstream.setDown(true));
  c.clock.after(2 * S + 500, () => jc.crashWorker(`${jc.id}-w2`));
  c.clock.after(8 * S, () => c.p.downstream.setDown(false));
  c.run(120 * S);
  const sc = jc.summary();
  return {
    producerDuplicate,
    ambiguousTimeouts: [ambiguous(true), ambiguous(false)],
    workerCrash: {
      entries: 1_000, workers: 3, commitEvery: 50, downstreamDownSec: [2, 8], crashAtSec: 2.5, replayed: sc.replayed, replayedAgain: sc.replayedAgain, succeeded: sc.outcomes.succeeded,
      duplicatesAbsorbed: c.p.downstream.stats.duplicates, effects: c.p.downstream.stats.effects, rebalances: jc.group.stats.rebalances, dlqDepthAfter: c.p.dlq.depth,
    },
  };
}

// ---------------------------------------------------------------------------
// 6. storm detection, DLQ limits, DLQ partitions
// ---------------------------------------------------------------------------

export function stormScenario() {
  const workload = { ...WORKLOAD, durationSec: 240, endSec: 300, poisonRate: 0.002 };
  const badDeploy = { badDeployFromSec: 120, rollbackSec: 180, failRate: 0.4 };
  const base = { strategy: 'retry-topics', parking: true, dlq: { maxEntries: 3_000 } };
  const runs = [['alert only', { pause: false }], ['alert + storm breaker', { pause: true, cooldownMs: 20_000 }]].map(([name, storm]) => {
    const timeline = [];
    let lastAdded = 0;
    const { row, pipeline: p, clock } = runSim({ name, ...base, storm }, {
      workload, badDeploy, failures: false,
      sample: (t, pl) => {
        if (t % 5 === 0 && t >= 110 && t <= 200) {
          timeline.push({ t, deadLettered5s: pl.dlq.stats.added - lastAdded, mainLag: pl.groups.main.lag(), breaker: pl.storm?.state ?? '-' });
        }
        if (t % 5 === 0) lastAdded = pl.dlq.stats.added;
      },
    });
    const alert = p.alerts.find((x) => x.at >= badDeploy.badDeployFromSec * S);
    const out = {
      run: name, dlqAdded: row.dlq, evicted: row.dlqEvicted, depthAtEnd: p.dlq.depth, parkedAtEnd: row.parkedAtEnd, p99Ms: row.p99Ms,
      baselineBeforeDeploy: p.alerts.length > 0 && alert ? alert.baseline : null,
      alertLimit: alert?.limit ?? null, alertAfterSec: alert ? r2(alert.at / S - badDeploy.badDeployFromSec) : null,
      breaker: (p.storm?.transitions ?? []).map((x) => ({ atSec: r1(x.at / S), to: x.to, ratio: x.ratio })),
      byFingerprint: p.dlq.summary().map(({ kind, class: cls, stackHash, count }) => ({ kind, class: cls, stackHash, count })),
      timeline,
    };
    return { out, p, clock };
  });
  // Retention: 15 days later, everything still open has expired.
  const { p, clock } = runs[0];
  const oldestAgeSecBefore = sec(p.dlq.oldestAgeMs());
  clock.run(clock.now() + 15 * 86_400 * S);
  const expired = p.dlq.expire();
  // Partitions of the DLQ: keyed like the source (by order) against a hypothetical key by merchant (Zipf).
  const perPartitionByOrder = runs[1].p.dlq.perPartition();
  const zipf = mulberry32(5);
  const weights = Array.from({ length: 200 }, (_, i) => 1 / (i + 1) ** 1.1);
  const total = weights.reduce((x, y) => x + y, 0);
  const byMerchant = new Array(8).fill(0);
  for (let i = 0; i < 3_000; i++) {
    let u = zipf() * total;
    let m = 0;
    while (u > weights[m] && m < weights.length - 1) u -= weights[m++];
    byMerchant[hashKey(`merchant-${m}`) % 8]++;
  }
  const spread = (a) => r2(Math.max(...a) / (a.reduce((x, y) => x + y, 0) / a.length));
  return {
    setup: '400 messages/s for 240 s, 0.2% background poison; a deploy at 120 s makes 40% of messages throw a TypeError until the rollback at 180 s; DLQ limit 3,000 entries',
    runs: runs.map((r) => r.out),
    retention: { maxAgeDays: 14, oldestAgeSecBefore, expiredAfter15Days: expired, depthAfter: p.dlq.depth },
    partitions: { keyedByOrder: perPartitionByOrder, keyedByOrderMaxOverMean: spread(perPartitionByOrder), keyedByMerchant: byMerchant, keyedByMerchantMaxOverMean: spread(byMerchant) },
  };
}

// ---------------------------------------------------------------------------
// 7. capacity
// ---------------------------------------------------------------------------

export function capacityScenario() {
  return capacityPlan();
}

/** Every worked example, by golden file name. */
export const SCENARIOS = {
  classification: classificationScenario,
  visibility: visibilityScenario,
  ordering: orderingScenario,
  backoff: backoffScenario,
  redrive: redriveScenario,
  storm: stormScenario,
  capacity: capacityScenario,
};
