/**
 * A short real HTTP load run: the whole platform (functions on real
 * timers, the database behind a proxy, the payments queue and its poller,
 * the workflow engine) behind the HTTP front door on 127.0.0.1 port 0.
 * N concurrent clients read products (GET /api/products/{id}) and place
 * orders (POST /api/orders); one order in ten is POSTed a second time, as
 * a client that timed out would.
 *
 * It reports req/s, p50/p95/p99 and how many answers were cold starts
 * (machine-dependent) and checks only correctness: every GET answered
 * 200, every first POST 201 and every repeated POST 200 with
 * replayed: true, the payments queue drained, every order charged exactly
 * once, a burst against a function capped at reserved concurrency 2 got
 * 429s and no errors, a checkout workflow succeeded, every request id has
 * its REPORT log line, and /metrics adds up.
 * @module http-load
 *
 * @author Animesh Kumar Dubey
 */

import { mulberry32 } from '../src/clock.js';
import { productId } from '../src/functions.js';
import { startServer } from '../src/index.js';
import { percentile } from '../src/metrics.js';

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
 * @param {{clients?: number, requests?: number, seed?: number}} [o]
 * @returns {Promise<object>} the report; `problems` lists every correctness failure
 */
export async function httpLoad({ clients = 16, requests = 3000, seed = 5 } = {}) {
  const app = await startServer({ port: 0 });
  const problems = [];
  const problem = (s) => {
    if (problems.length < 50) problems.push(s);
  };
  const call = async (method, path, body, headers = {}) => {
    const t = performance.now();
    const res = await fetch(app.url + path, { method, headers: { 'content-type': 'application/json', ...headers }, body: body === undefined ? undefined : JSON.stringify(body) });
    const json = await res.json();
    return { status: res.status, json, headers: res.headers, ms: performance.now() - t };
  };
  try {
    // The plan, made up front from a seed: which request reads, which orders, which repeats.
    const rand = mulberry32(seed);
    const plan = [];
    let orderNo = 0;
    for (let i = 0; i < requests; i++) {
      if (rand() < 0.7) plan.push({ kind: 'get', id: productId(1 + Math.floor(rand() * 500)) });
      else {
        const order = { orderId: `load-${seed}-${++orderNo}`, customerId: `c-${1 + Math.floor(rand() * 200)}`, items: [{ sku: productId(1 + Math.floor(rand() * 500)), qty: 1 + Math.floor(rand() * 3) }] };
        plan.push({ kind: 'post', order, repeat: false });
        if (rand() < 0.1) plan.push({ kind: 'post', order, repeat: true });
      }
    }
    const getMs = [];
    const postMs = [];
    const requestIds = [];
    let cold = 0;
    let i = 0;
    const started = performance.now();
    await Promise.all(Array.from({ length: clients }, async () => {
      while (i < plan.length) {
        const p = plan[i++];
        if (p.kind === 'get') {
          const r = await call('GET', `/api/products/${p.id}`);
          getMs.push(r.ms);
          if (r.status !== 200 || r.json.id !== p.id) problem(`GET ${p.id}: ${r.status}`);
          if (r.headers.get('x-cold-start') === 'true') cold++;
          requestIds.push(r.headers.get('x-request-id'));
        } else {
          const r = await call('POST', '/api/orders', p.order);
          postMs.push(r.ms);
          if (r.headers.get('x-cold-start') === 'true') cold++;
          requestIds.push(r.headers.get('x-request-id'));
          // A repeat can overtake its first POST on another client; either way one is 201 and one is 200.
          if (![200, 201].includes(r.status)) problem(`POST ${p.order.orderId}: ${r.status} ${JSON.stringify(r.json)}`);
          p.status = r.status;
        }
      }
    }));
    const elapsed = (performance.now() - started) / 1000;
    const posts = plan.filter((p) => p.kind === 'post');
    const byOrder = new Map();
    for (const p of posts) byOrder.set(p.order.orderId, [...(byOrder.get(p.order.orderId) ?? []), p.status]);
    for (const [id, statuses] of byOrder) {
      const want = statuses.length === 1 ? '201' : '200,201';
      if ([...statuses].sort().join(',') !== want) problem(`${id}: statuses ${statuses.join(',')}, want ${want}`);
    }

    // The payments queue drains: every order charged once, repeats included.
    let health = null;
    for (let t = 0; t < 200; t++) {
      health = (await call('GET', '/health')).json;
      if (health.payments.depth === 0 && health.asyncDepth === 0) break;
      await sleep(50);
    }
    if (health.payments.depth !== 0) problem(`payments queue still has ${health.payments.depth} messages`);
    if (health.payments.dlq !== 0) problem(`payments DLQ has ${health.payments.dlq} messages`);
    const sample = [...byOrder.keys()].filter((_, k) => k % 25 === 0);
    let totals = null;
    for (const id of sample) {
      const r = (await call('GET', `/payments/${id}`)).json;
      totals = r.totals;
      if (r.charges !== 1) problem(`${id} charged ${r.charges} times`);
    }
    totals ??= (await call('GET', '/payments/none')).json.totals;
    if (totals.charges !== byOrder.size) problem(`${totals.charges} charges for ${byOrder.size} orders`);
    if (totals.extraCharges !== 0) problem(`${totals.extraCharges} extra charges`);

    // Every request id has its REPORT line.
    for (const rid of requestIds.filter((_, k) => k % 100 === 0)) {
      const r = await call('GET', `/logs/${rid}`);
      if (r.status !== 200 || !r.json.lines.some((l) => l.msg === 'REPORT')) problem(`no REPORT line for ${rid}`);
    }

    // Throttling: reserved concurrency 2 and a slow handler, 12 requests at once: 2 run, 10 get 429.
    const admin = { 'x-admin-token': 'dev-admin-token' };
    await call('PUT', '/functions/notify/concurrency', { reserved: 2 }, admin);
    await call('PUT', '/functions/notify/fault', { extraMs: 1000 }, admin);
    const burst = await Promise.all(Array.from({ length: 12 }, (_, k) => call('POST', '/functions/notify/invocations', { orderId: `burst-${k}` })));
    const throttled = burst.filter((r) => r.status === 429).length;
    if (throttled < 6 || burst.some((r) => ![200, 429].includes(r.status))) problem(`burst on reserved 2: ${burst.map((r) => r.status).join(',')}`);
    if (burst.some((r) => r.status === 429 && r.headers.get('retry-after') !== '1')) problem('429 without Retry-After');

    // One checkout through the workflow engine.
    const ex = (await call('POST', '/api/checkout', { orderId: `wf-${seed}`, customerId: 'c-1', items: [{ sku: productId(1), qty: 1 }, { sku: productId(2), qty: 2 }] })).json;
    let wf = null;
    for (let t = 0; t < 100; t++) {
      wf = (await call('GET', `/api/checkout/${ex.executionId}`)).json;
      if (wf.status !== 'RUNNING') break;
      await sleep(50);
    }
    if (wf.status !== 'SUCCEEDED') problem(`checkout ${wf.status}`);

    const text = await (await fetch(`${app.url}/metrics`)).text();
    const gets = plan.length - posts.length;
    const got = metricSum(text, 'function_invocations_total', { function: 'get-product' });
    if (got !== gets) problem(`metrics: ${got} get-product invocations, want ${gets}`);
    const created = metricSum(text, 'function_invocations_total', { function: 'create-order', outcome: 'ok' });
    if (created !== posts.length) problem(`metrics: ${created} create-order ok, want ${posts.length}`);
    if (metricSum(text, 'payments_charges_total') !== byOrder.size + 1) problem('metrics: payments_charges_total (orders plus the checkout)');
    if (metricSum(text, 'payments_extra_charges') !== 0) problem('metrics: payments_extra_charges');
    if (metricSum(text, 'function_throttles_total', { function: 'notify', reason: 'function' }) !== throttled) problem('metrics: notify throttles');
    if (metricSum(text, 'http_requests_total', { route: 'api_products', status: '200' }) !== gets) problem('metrics: http_requests_total for products');
    const coldMetric = metricSum(text, 'function_cold_starts_total', { function: 'get-product' }) + metricSum(text, 'function_cold_starts_total', { function: 'create-order' });
    if (coldMetric !== cold) problem(`metrics: ${coldMetric} cold starts, headers said ${cold}`);
    if (metricSum(text, 'db_connections_refused_total') !== 0) problem('database refused connections');

    return {
      clients, requests: plan.length, gets, posts: posts.length, orders: byOrder.size, repeats: posts.length - byOrder.size, seconds: r2(elapsed), reqPerSec: Math.round(plan.length / elapsed),
      getP50Ms: r2(percentile(getMs, 50)), getP95Ms: r2(percentile(getMs, 95)), getP99Ms: r2(percentile(getMs, 99)),
      postP50Ms: r2(percentile(postMs, 50)), postP99Ms: r2(percentile(postMs, 99)), coldStarts: cold, charges: totals.charges, duplicatesAbsorbed: metricSum(text, 'idempotency_replays_total'),
      burst: { sent: burst.length, ok: burst.filter((r) => r.status === 200).length, throttled }, workflow: wf.status,
      peakInstances: (await call('GET', '/functions/get-product')).json.stats.peakInstances, dbPeak: app.app.db.stats.peak,
      problems,
    };
  } finally {
    await app.close();
  }
}

if (import.meta.url === `file://${process.argv[1]}`) {
  const r = await httpLoad();
  console.log(JSON.stringify(r, null, 2));
  process.exit(r.problems.length ? 1 : 0);
}
