/**
 * A short real HTTP load run: the whole stack (the facade, the legacy
 * monolith, the orders and customers services and the CDC replicator) on
 * 127.0.0.1 port 0, N concurrent clients making a few thousand requests
 * with the rules `make run` starts with (orders reads 10% canary plus 25%
 * shadow, order creation and customer reads in shadow mode). It reports
 * req/s and p50/p95/p99, which depend on the machine, and checks only
 * correctness:
 *
 *   - every response has the expected status and an x-backend header;
 *   - /metrics agrees with the clients, per route and per backend;
 *   - shadowed POST /orders charged no card twice (the new service ran in
 *     dry-run mode: real charges equal orders placed, none by orders-svc);
 *   - shadow comparisons found no mismatch (replication lag is counted
 *     apart, as 'lag');
 *   - the keep-alive pools reused their sockets.
 * @module http-load
 *
 * @author Animesh Kumar Dubey
 */

import { mulberry32 } from '../src/clock.js';
import { startStack } from '../src/index.js';
import { percentile } from '../src/metrics.js';

const r2 = (x) => Math.round(x * 100) / 100;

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

const TENANTS = ['acme', 'initech', 'globex', 'umbrella', 'hooli', 'stark', 'wayne', 'tyrell'];

/**
 * @param {{clients?: number, requests?: number, seed?: number}} [o]
 * @returns {Promise<object>} the report; `problems` lists every correctness failure
 */
export async function httpLoad({ clients = 16, requests = 3000, seed = 11 } = {}) {
  // Generous timeouts: a busy CI machine must not turn into fallbacks. This
  // run is about correctness, not speed.
  const stack = await startStack({ port: 0, timeoutMs: { legacy: 10_000, new: 10_000 } });
  const problems = [];
  try {
    const rand = mulberry32(seed);
    const plan = [];
    for (let i = 0; i < requests; i++) {
      const u = rand();
      const user = `u${Math.floor(rand() * 500)}`;
      const tenant = TENANTS[Math.floor(rand() * TENANTS.length)];
      const cust = `c-${String(1 + Math.floor(rand() * 400)).padStart(5, '0')}`;
      if (u < 0.6) {
        const id = `o-${String(1 + Math.floor(rand() * rand() * 2000)).padStart(7, '0')}`;
        plan.push({ route: 'orders_get', method: 'GET', path: `/orders/${id}`, user, tenant, status: 200, check: (b) => b.id === id && Array.isArray(b.lines) });
      } else if (u < 0.82) {
        plan.push({ route: 'customers_get', method: 'GET', path: `/customers/${cust}`, user, tenant, status: 200, check: (b) => b.id === cust && typeof b.email === 'string' });
      } else if (u < 0.94) {
        const body = { customerId: cust, currency: 'USD', lines: [{ sku: `SKU-${1 + Math.floor(rand() * 500)}`, qty: 1 + Math.floor(rand() * 3), priceCents: 100 + Math.floor(rand() * 20_000) }] };
        plan.push({ route: 'orders_create', method: 'POST', path: '/orders', user, tenant, body, key: `load-${i}`, status: 201, check: (b) => /^o-\d{7}$/.test(b.id) && b.customerId === cust });
      } else {
        const email = `load${i}@${tenant}.example`;
        plan.push({ route: 'customers_update', method: 'PUT', path: `/customers/${cust}`, user, tenant, body: { email }, status: 200, check: (b) => b.email === email });
      }
    }

    const latencies = [];
    const perRoute = {};
    const perBackend = { legacy: 0, new: 0 };
    let next = 0;
    const started = performance.now();
    await Promise.all(Array.from({ length: clients }, async () => {
      while (next < plan.length) {
        const p = plan[next++];
        const headers = { 'x-user-id': p.user, 'x-tenant-id': p.tenant };
        if (p.body) headers['content-type'] = 'application/json';
        if (p.key) headers['idempotency-key'] = p.key;
        const t = performance.now();
        const res = await fetch(stack.url + p.path, { method: p.method, headers, body: p.body ? JSON.stringify(p.body) : undefined });
        const text = await res.text();
        latencies.push(performance.now() - t);
        perRoute[p.route] = (perRoute[p.route] ?? 0) + 1;
        const backend = res.headers.get('x-backend');
        if (backend in perBackend) perBackend[backend]++;
        else problems.push(`${p.method} ${p.path}: x-backend is ${backend}`);
        if (res.status !== p.status) {
          problems.push(`${p.method} ${p.path}: status ${res.status} ${text.slice(0, 80)}`);
          continue;
        }
        if (!p.check(JSON.parse(text))) problems.push(`${p.method} ${p.path}: unexpected body ${text.slice(0, 80)}`);
      }
    }));
    const elapsed = (performance.now() - started) / 1000;

    // Shadow calls run after the user's answer: let them finish.
    for (let i = 0; i < 100 && stack.shadower.inFlight > 0; i++) await new Promise((r) => setTimeout(r, 20));

    const text = await (await fetch(`${stack.url}/metrics`)).text();
    for (const [route, n] of Object.entries(perRoute)) {
      const seen = metricSum(text, 'facade_requests_total', { route });
      if (seen !== n) problems.push(`/metrics counted ${seen} ${route} requests, clients made ${n}`);
    }
    for (const [backend, n] of Object.entries(perBackend)) {
      const seen = metricSum(text, 'facade_requests_total', { backend });
      if (seen !== n) problems.push(`/metrics counted ${seen} requests on ${backend}, clients saw ${n}`);
    }
    const creates = perRoute.orders_create ?? 0;
    const charges = metricSum(text, 'effects_payment_charges_total');
    const shadowCharges = metricSum(text, 'effects_payment_charges_total', { by: 'orders-svc' });
    if (charges !== creates || shadowCharges !== 0) problems.push(`${creates} orders placed, ${charges} real charges (${shadowCharges} by the shadowed service)`);
    const shadow = Object.fromEntries(['match', 'mismatch', 'lag', 'error', 'dropped', 'skipped'].map((r) => [r, metricSum(text, 'shadow_requests_total', { result: r })]));
    if (shadow.mismatch > 0 || shadow.error > 0) problems.push(`shadow: ${shadow.mismatch} mismatches, ${shadow.error} errors, first: ${JSON.stringify(stack.shadower.samples[0] ?? null)}`);
    if (shadow.match === 0) problems.push('shadow: nothing was compared');
    const opened = metricSum(text, 'facade_pool_connections_opened_total');
    if (opened > 3 * 64) problems.push(`keep-alive: ${opened} connections opened`);

    return {
      clients,
      requests: plan.length,
      reqPerSec: Math.round(plan.length / elapsed),
      p50Ms: r2(percentile(latencies, 50)),
      p95Ms: r2(percentile(latencies, 95)),
      p99Ms: r2(percentile(latencies, 99)),
      onNew: perBackend.new,
      onLegacy: perBackend.legacy,
      shadowCompared: shadow.match + shadow.mismatch + shadow.lag,
      shadowMismatches: shadow.mismatch,
      shadowLag: shadow.lag,
      realCharges: charges,
      connectionsOpened: opened,
      problems,
    };
  } finally {
    await stack.close();
  }
}

if (process.argv[1] && import.meta.url.endsWith(process.argv[1].split('/').pop())) {
  const r = await httpLoad();
  console.log(JSON.stringify(r, null, 2));
  if (r.problems.length) process.exit(1);
}
