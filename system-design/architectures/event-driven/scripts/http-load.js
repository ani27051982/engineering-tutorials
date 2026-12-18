/**
 * A short real HTTP load run: the whole system (bus, five services, two
 * projections, one consumer group per service on real timers) and the
 * HTTP API on 127.0.0.1 port 0. N concurrent clients each place orders
 * (POST /orders) and read them back at once with X-Min-Version: 1 (read
 * your own write).
 *
 * It reports req/s and p50/p95/p99 (machine-dependent) and checks only
 * correctness: every POST answered 201, every read-your-write GET found
 * the order, every order reached DELIVERED or CANCELLED, every flow
 * rebuilt from logs is complete with an unbroken causation chain, the
 * analytics projection counts every order once and a replay gives the same
 * numbers, and /metrics adds up (events published, lag 0, nothing in the
 * DLQ).
 * @module http-load
 *
 * @author Animesh Kumar Dubey
 */

import { startServer } from '../src/index.js';
import { percentile } from '../src/metrics.js';
import { orderStream } from '../src/simulation.js';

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

/**
 * @param {{clients?: number, orders?: number, seed?: number, flowsToCheck?: number}} [o]
 * @returns {Promise<object>} the report; `problems` lists every correctness failure
 */
export async function httpLoad({ clients = 16, orders = 2000, seed = 11, flowsToCheck = 200 } = {}) {
  const app = await startServer({ port: 0 });
  const problems = [];
  const problem = (s) => {
    if (problems.length < 50) problems.push(s);
  };
  try {
    const next = orderStream(seed);
    const inputs = Array.from({ length: orders }, () => next());
    const placed = [];
    const postMs = [];
    const getMs = [];
    const sources = {};
    let i = 0;
    const started = performance.now();
    await Promise.all(Array.from({ length: clients }, async (_, c) => {
      while (i < orders) {
        const k = i++;
        const cid = `load-${c}-${k}`;
        let t0 = performance.now();
        const res = await fetch(`${app.url}/orders`, { method: 'POST', headers: { 'content-type': 'application/json', 'x-correlation-id': cid }, body: JSON.stringify(inputs[k]) });
        const body = await res.json();
        postMs.push(performance.now() - t0);
        if (res.status !== 201 || !/^ord-/.test(body.orderId) || res.headers.get('x-correlation-id') !== cid || res.headers.get('x-order-version') !== '1') {
          problem(`POST ${k}: ${res.status} ${JSON.stringify(body)}`);
          continue;
        }
        placed.push({ orderId: body.orderId, cid });
        t0 = performance.now();
        const g = await fetch(`${app.url}/orders/${body.orderId}`, { headers: { 'x-min-version': '1' } });
        const order = await g.json();
        getMs.push(performance.now() - t0);
        const src = g.headers.get('x-read-source');
        sources[src] = (sources[src] ?? 0) + 1;
        if (g.status !== 200 || order.orderId !== body.orderId || !(order.version >= 1)) problem(`GET ${body.orderId} with X-Min-Version 1: ${g.status} ${JSON.stringify(order)}`);
      }
    }));
    const elapsed = (performance.now() - started) / 1000;

    // Wait for every order to finish its flow (the consumers run on real timers).
    const view = app.sys.view;
    const terminal = () => placed.filter((p) => ['DELIVERED', 'CANCELLED'].includes(view.orders.get(p.orderId)?.status)).length;
    for (let w = 0; w < 300 && terminal() < placed.length; w++) await sleep(50);
    const done = terminal();
    if (done !== placed.length) problem(`${placed.length - done} orders did not reach DELIVERED or CANCELLED`);
    let delivered = 0;
    let cancelled = 0;
    for (const p of placed) {
      const s = view.orders.get(p.orderId)?.status;
      if (s === 'DELIVERED') delivered++;
      if (s === 'CANCELLED') cancelled++;
    }

    // Flows rebuilt from logs: complete, linear causation chain, the right services.
    const step = Math.max(1, Math.floor(placed.length / flowsToCheck));
    let flowsChecked = 0;
    for (let k = 0; k < placed.length; k += step) {
      const { cid, orderId } = placed[k];
      const res = await fetch(`${app.url}/flows/${cid}`);
      const f = await res.json();
      flowsChecked++;
      const want = view.orders.get(orderId)?.status === 'CANCELLED' ? 3 : 6;
      if (res.status !== 200 || !f.complete || f.events !== want) {
        problem(`flow ${cid}: ${res.status} complete=${f.complete} events=${f.events}`);
        continue;
      }
      for (let s = 1; s < f.steps.length; s++) if (f.steps[s].causationId !== f.steps[s - 1].eventId) problem(`flow ${cid}: step ${s} not caused by step ${s - 1}`);
      for (const s of f.steps) if (!s.handledBy.includes('view') || !s.handledBy.includes('analytics')) problem(`flow ${cid}: ${s.type} not seen by both projections`);
    }

    // Analytics counts every order once; a replay from the log gives the same answer.
    const a = await (await fetch(`${app.url}/analytics`)).json();
    if (a.orders !== placed.length || a.delivered + a.cancelled !== placed.length) problem(`analytics: ${a.orders} orders, ${a.delivered} delivered, ${a.cancelled} cancelled for ${placed.length}`);
    const replay = await (await fetch(`${app.url}/admin/replay`, { method: 'POST', headers: { 'x-admin-token': 'dev-admin-token' } })).json();
    if (!replay.matchesLive) problem('replay of the log did not rebuild the same analytics');

    // /metrics adds up.
    const m = await (await fetch(`${app.url}/metrics`)).text();
    const published = metricSum(m, 'events_published_total');
    const expected = delivered * 6 + cancelled * 3;
    if (published !== expected) problem(`events_published_total ${published}, expected ${expected}`);
    if (metricSum(m, 'consumer_lag_events') !== 0) problem(`consumer lag ${metricSum(m, 'consumer_lag_events')} after the run`);
    if (metricSum(m, 'dlq_depth') !== 0) problem('events in the DLQ');
    if (metricSum(m, 'http_requests_total', { route: 'orders_post', status: '201' }) !== placed.length) problem('http_requests_total for POST /orders does not match');
    if (metricSum(m, 'read_your_writes_total') !== placed.length) problem('read_your_writes_total does not match the GETs');
    if (metricSum(m, 'order_flow_duration_seconds_count') !== placed.length) problem('order_flow_duration_seconds_count does not match the orders');
    const flowP99 = app.metrics.flow.summary().p99 * 1000;

    return {
      clients, orders: placed.length, requests: postMs.length + getMs.length, reqPerSec: Math.round((postMs.length + getMs.length) / elapsed),
      postP50Ms: r2(percentile(postMs, 50)), postP99Ms: r2(percentile(postMs, 99)),
      getP50Ms: r2(percentile(getMs, 50)), getP95Ms: r2(percentile(getMs, 95)), getP99Ms: r2(percentile(getMs, 99)),
      flowP99Ms: r2(flowP99), readSources: sources, delivered, cancelled, eventsPublished: published, flowsChecked, replayEvents: replay.events, problems,
    };
  } finally {
    await app.close();
  }
}
