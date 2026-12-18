/**
 * A short real HTTP load run: the whole pipeline (topic, processor, retry
 * tiers, parking lot, DLQ, redrive, both breakers, the fake fulfilment
 * service) on real timers, and the HTTP API on 127.0.0.1 port 0. The tier
 * delays are scaled by 0.01 (5 s, 1 m, 10 m become 50 ms, 600 ms, 6 s).
 *
 * N concurrent clients each take orders from a shared list and POST the
 * three events of an order in sequence (so they are published in order).
 * Mixed in, deterministically by order number:
 *
 * - poison: 1 order in 100 sends OrderCreated with `qty` (a bad build);
 * - business: 1 order in 100 has an item out of stock (rejected);
 * - transient: the first call for 1 message in 20 answers 503 (it goes
 *   through the 5 s tier, then succeeds).
 *
 * When the pipeline is quiet, it starts a redrive of the SchemaError
 * entries with the named fix, and waits for it.
 *
 * It reports req/s and p50/p95/p99 (machine-dependent) and checks only
 * correctness: every POST answered 202; before the redrive, the DLQ holds
 * exactly the poison orders (one fingerprint) with their later events
 * parked; after it, every good and poison order is SHIPPED with its events
 * applied in order, every rejected order is REJECTED, the DLQ, the parking
 * lot and the hold table are empty, and /metrics adds up (published,
 * dead-lettered, retried, replayed, lag 0).
 * @module http-load
 *
 * Author: Animesh Kumar Dubey
 */

import { startServer } from '../src/index.js';
import { hashKey } from '../src/broker.js';
import { percentile } from '../src/metrics.js';
import { orderEvents, WAREHOUSES } from '../src/messages.js';

const r2 = (x) => Math.round(x * 100) / 100;
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

/** Sums every sample of a metric whose labels match `filter`. */
export function metricSum(text, name, filter = {}) {
  let total = 0;
  for (const line of text.split('\n')) {
    if (!line.startsWith(`${name}{`) && !line.startsWith(`${name} `)) continue;
    const labels = Object.fromEntries([...line.matchAll(/(\w+)="([^"]*)"/g)].map((m) => [m[1], m[2]]));
    if (Object.entries(filter).every(([k, v]) => labels[k] === v)) total += Number(line.slice(line.lastIndexOf(' ') + 1));
  }
  return total;
}

/** What order `i` of a run is. */
export function orderKind(i) {
  if (i % 100 === 7) return 'poison';
  if (i % 100 === 42) return 'oos';
  return 'good';
}

/**
 * @param {{clients?: number, orders?: number, quietTimeoutMs?: number}} [o]
 * @returns {Promise<object>} the report; `problems` lists every correctness failure
 */
export async function httpLoad({ clients = 16, orders = 1_000, quietTimeoutMs = 30_000 } = {}) {
  const failedOnce = new Set();
  const app = await startServer({
    port: 0, tierScale: 0.01,
    downstreamOptions: {
      // The first call for 1 message in 20 answers 503 (a blip), whatever the order.
      failWhen: (req) => hashKey(`${req.idempotencyKey}/blip`) % 20 === 0 && !failedOnce.has(req.idempotencyKey) && Boolean(failedOnce.add(req.idempotencyKey)),
    },
  });
  const p = app.pipeline;
  const problems = [];
  const problem = (s) => {
    if (problems.length < 50) problems.push(s);
  };
  const getJson = async (path, headers = {}) => {
    const res = await fetch(app.url + path, { headers });
    return [res.status, await res.json()];
  };
  const getMetrics = async () => (await fetch(`${app.url}/metrics`)).text();
  try {
    const ids = Array.from({ length: orders }, (_, i) => `ord-l${i.toString(36)}`);
    const kinds = ids.map((_, i) => orderKind(i));
    const postMs = [];
    let next = 0;
    let posts = 0;
    const started = performance.now();
    await Promise.all(Array.from({ length: clients }, async (_, c) => {
      while (next < orders) {
        const i = next++;
        const items = kinds[i] === 'oos' ? [{ sku: 'sku-oos', quantity: 1 }] : [{ sku: `sku-${i % 13}`, quantity: 1 + (i % 3) }];
        const events = orderEvents(ids[i], { warehouse: WAREHOUSES[i % 8], items });
        if (kinds[i] === 'poison') events[0].items = [{ sku: 'sku-1', qty: 2 }];
        for (const [k, e] of events.entries()) {
          const t0 = performance.now();
          const res = await fetch(`${app.url}/orders`, { method: 'POST', headers: { 'content-type': 'application/json', 'x-request-id': `load-${c}-${i}-${k}` }, body: JSON.stringify(e) });
          const body = await res.json();
          postMs.push(performance.now() - t0);
          posts++;
          if (res.status !== 202) problem(`POST ${ids[i]} seq ${e.seq}: ${res.status}`);
          else if (body.requestId !== `load-${c}-${i}-${k}`) problem(`POST ${ids[i]}: request id not echoed`);
        }
      }
    }));
    const postSec = (performance.now() - started) / 1000;

    const count = (k) => kinds.filter((x) => x === k).length;
    const good = count('good');
    const poison = count('poison');
    const oos = count('oos');

    // Wait until the pipeline is quiet: every message done, rejected, dead-lettered or parked.
    const quiet = async (want) => {
      const until = performance.now() + quietTimeoutMs;
      for (;;) {
        const s = p.stats;
        if (s.done === want.done && s.rejected === want.rejected && s.deadLettered === want.dlq && p.parkedNow === want.parked && p.totalLag() === 0) return true;
        if (performance.now() > until) return false;
        await sleep(20);
      }
    };
    const before = { done: good * 3, rejected: oos * 3, dlq: poison, parked: poison * 2 };
    if (!(await quiet(before))) problem(`pipeline not quiet before the redrive: ${JSON.stringify({ done: p.stats.done, rejected: p.stats.rejected, dlq: p.stats.deadLettered, parked: p.parkedNow, lag: p.lag() })}`);
    const drainSec = (performance.now() - started) / 1000;

    const [, summary] = await getJson('/dlq/summary');
    if (summary.depth !== poison) problem(`DLQ depth ${summary.depth}, want ${poison}`);
    if (summary.groups.length !== 1 || summary.groups[0].class !== 'SchemaError' || summary.groups[0].count !== poison) problem(`DLQ summary: ${JSON.stringify(summary.groups)}`);
    const [, sample] = await getJson(`/orders/${ids[7]}`);
    if (sample.held?.state !== 'dlq' || sample.held?.parked !== 2) problem(`poison order ${ids[7]} not held with 2 parked: ${JSON.stringify(sample.held)}`);
    const m1 = await getMetrics();
    if (metricSum(m1, 'dlq_depth') !== poison) problem('dlq_depth in /metrics');
    if (metricSum(m1, 'parked_messages') !== poison * 2) problem('parked_messages in /metrics');
    if (metricSum(m1, 'dlq_oldest_message_age_seconds') <= 0) problem('dlq_oldest_message_age_seconds should be > 0');

    // Fix and replay.
    const t0 = performance.now();
    const res = await fetch(`${app.url}/admin/redrive`, {
      method: 'POST', headers: { 'content-type': 'application/json', 'x-admin-token': 'dev-admin-token', 'x-request-id': 'load-redrive' },
      body: JSON.stringify({ filter: { errorClass: 'SchemaError' }, fix: 'rename-qty-to-quantity', ratePerSec: 500, workers: 2 }),
    });
    const job = await res.json();
    if (res.status !== 202) problem(`POST /admin/redrive: ${res.status}`);
    const after = { done: (good + poison) * 3, rejected: oos * 3, dlq: poison, parked: 0 };
    if (!(await quiet(after))) problem(`pipeline not quiet after the redrive: ${JSON.stringify({ done: p.stats.done, parked: p.parkedNow, dlq: p.dlq.depth })}`);
    const redriveSec = (performance.now() - t0) / 1000;
    const [, js] = await getJson(`/admin/redrive/${job.id}`, { 'x-admin-token': 'dev-admin-token' });
    if (js.replayed !== poison || js.outcomes.succeeded !== poison) problem(`redrive job: ${JSON.stringify(js)}`);

    // Every order ended where it should, in order.
    const ds = p.downstream;
    for (const [i, id] of ids.entries()) {
      const o = ds.order(id);
      const want = kinds[i] === 'oos' ? 'REJECTED' : 'SHIPPED';
      if (!o || o.status !== want || (want === 'SHIPPED' && (o.lastSeq !== 3 || o.shipments !== 1))) problem(`${id} (${kinds[i]}): ${JSON.stringify(o)}`);
    }
    if (ds.stats.outOfOrder !== 0 || ds.stats.staleOverwrites !== 0 || ds.stats.doubleShipments !== 0) problem(`order broken: ${JSON.stringify(ds.stats)}`);
    if (p.dlq.depth !== 0 || p.heldKeys !== 0 || p.parkedNow !== 0) problem(`left over: DLQ ${p.dlq.depth}, held ${p.heldKeys}, parked ${p.parkedNow}`);
    const checked = Math.min(100, orders);
    for (let i = 0; i < checked; i++) {
      const [status, o] = await getJson(`/orders/${ids[i]}`);
      if (status !== 200 || o.applied.status !== (kinds[i] === 'oos' ? 'REJECTED' : 'SHIPPED') || o.held !== null) problem(`GET /orders/${ids[i]}: ${status} ${JSON.stringify(o)}`);
    }

    const m = await getMetrics();
    const blips = failedOnce.size;
    const want = [
      ['messages_published_total', { topic: 'orders' }, orders * 3],
      ['messages_published_total', { topic: 'orders.redrive' }, poison],
      ['messages_terminal_total', { outcome: 'done' }, (good + poison) * 3],
      ['messages_terminal_total', { outcome: 'rejected' }, oos * 3],
      ['messages_terminal_total', { outcome: 'dlq' }, poison],
      ['dlq_dead_lettered_total', { kind: 'poison', error_class: 'SchemaError' }, poison],
      ['retries_scheduled_total', { tier: '5s' }, blips],
      ['retries_scheduled_total', { tier: '1m' }, 0],
      ['redrive_replayed_total', {}, poison],
      ['redrive_succeeded_total', {}, poison],
      ['dlq_depth', {}, 0],
      ['parked_messages', {}, 0],
      ['held_keys', {}, 0],
      ['consumer_lag_messages', {}, 0],
      ['dlq_evicted_total', {}, 0],
      ['http_requests_total', { route: 'orders_post', status: '202' }, orders * 3],
    ];
    for (const [name, filter, value] of want) {
      const got = metricSum(m, name, filter);
      if (got !== value) problem(`${name}${JSON.stringify(filter)} = ${got}, want ${value}`);
    }
    const e2e = app.metrics.e2e.summary({ outcome: 'done' });
    return {
      clients, orders, messages: orders * 3, posts, good, poison, oos, transientBlips: blips,
      postSec: r2(postSec), reqPerSec: Math.round(posts / postSec),
      postP50Ms: r2(percentile(postMs, 50)), postP95Ms: r2(percentile(postMs, 95)), postP99Ms: r2(percentile(postMs, 99)),
      e2eP50Ms: r2(e2e.p50 * 1000), e2eP95Ms: r2(e2e.p95 * 1000), e2eP99Ms: r2(e2e.p99 * 1000),
      drainSec: r2(drainSec), redriveSec: r2(redriveSec), parkedReleased: p.stats.released, alerts: p.alerts.length,
      breakerOpens: Object.fromEntries(p.breakers.map((b) => [b.name, b.stats.opened])), problems,
    };
  } finally {
    await app.close();
  }
}
