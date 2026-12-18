/**
 * A short real HTTP load run against the service on 127.0.0.1, port 0.
 *
 * Stateless run: 4 in-process instances behind the round-robin balancer,
 * store replicas trailing by 5 ms (so read-your-writes is exercised for
 * real). N concurrent clients take shoppers from a shared list; each one
 * logs in, adds three items (each add followed at once by a cart read
 * that sends X-Cart-Version), looks at a product and checks out. When a
 * third of the shoppers are done the fleet scales out to 7 instances, at
 * two thirds it scales in to 2 (each leaving instance drains: readiness
 * false, keep serving, stop accepting, finish in-flight, stop).
 *
 * Then a short stateful run on 4 instances, same shoppers, to show the
 * bug on a real server (a 401 on a session that was just issued).
 *
 * It prints req/s and p50/p95/p99 (machine-dependent) and checks only
 * correctness: every request of the stateless run answered 200, every
 * cart read showed every item added before it, every checkout ordered
 * exactly the three items, no request was refused or cut while instances
 * came and went, and /metrics adds up.
 * @module http-load
 *
 * Author: Animesh Kumar Dubey
 */

import { startServer } from '../src/index.js';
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

/**
 * Runs shoppers against a started app.
 * @returns {Promise<object>}
 */
async function shoppers(app, { clients, users, prefix, onProgress = () => {} }) {
  const st = { requests: 0, byStatus: {}, ms: [], staleViews: 0, badCheckouts: 0, loggedOut: 0, instances: new Set(), problems: [] };
  const problem = (s) => {
    if (st.problems.length < 50) st.problems.push(s);
  };
  const call = async (method, path, { body, session, cv, ip }) => {
    const headers = { 'x-forwarded-for': ip, 'x-request-id': `${prefix}-${st.requests}` };
    if (body) headers['content-type'] = 'application/json';
    if (session) headers.authorization = `Bearer ${session}`;
    if (cv) headers['x-cart-version'] = String(cv);
    const t0 = performance.now();
    const res = await fetch(app.url + path, { method, headers, body: body ? JSON.stringify(body) : undefined });
    const json = await res.json();
    st.ms.push(performance.now() - t0);
    st.requests++;
    st.byStatus[res.status] = (st.byStatus[res.status] ?? 0) + 1;
    const inst = res.headers.get('x-instance');
    if (inst) st.instances.add(inst);
    return { status: res.status, body: json, cv: Number(res.headers.get('x-cart-version') ?? 0) };
  };
  let next = 0;
  let done = 0;
  const started = performance.now();
  await Promise.all(Array.from({ length: clients }, async () => {
    while (next < users) {
      const u = next++;
      const ip = `10.9.${(u >> 8) & 255}.${u & 255}`;
      const login = await call('POST', '/login', { body: { user: `${prefix}${u}` }, ip });
      const session = login.body.session;
      let cv = 0;
      const added = [];
      for (let k = 0; k < 3; k++) {
        const sku = `sku-${u.toString(36)}x${k}`;
        const add = await call('POST', '/cart/items', { body: { sku }, session, cv, ip });
        if (add.status === 200) {
          added.push(sku);
          cv = Math.max(cv, add.cv);
        } else if (add.status === 401) st.loggedOut++;
        const view = await call('GET', '/cart', { session, cv, ip });
        if (view.status === 401) st.loggedOut++;
        else if (view.status === 200 && added.some((s) => !view.body.items.includes(s))) st.staleViews++;
      }
      await call('GET', `/products/sku-${u % 50}`, { ip });
      const ck = await call('POST', '/checkout', { session, ip });
      if (ck.status === 401) st.loggedOut++;
      const ordered = ck.status === 200 ? ck.body.ordered : [];
      if (ordered.length !== 3 || added.some((s) => !ordered.includes(s))) st.badCheckouts++;
      done++;
      onProgress(done);
    }
  }));
  st.sec = (performance.now() - started) / 1000;
  return st;
}

/**
 * @param {{clients?: number, users?: number, statefulUsers?: number}} [o]
 * @returns {Promise<object>} the report; `problems` lists every correctness failure
 */
export async function httpLoad({ clients = 16, users = 600, statefulUsers = 100 } = {}) {
  const problems = [];
  const problem = (s) => {
    if (problems.length < 50) problems.push(s);
  };
  // ---- stateless, scaling 4 -> 7 -> 2 during the run ------------------------
  const app = await startServer({
    port: 0, mode: 'stateless', instances: 4, paymentMs: 5, instancePreStopMs: 100, hcIntervalMs: 20,
    replicaLagMs: 5, trustForwardedFor: true, config: { rateLimit: 1000 },
  });
  const scaling = [];
  const admin = (path, body) => fetch(app.url + path, { method: 'POST', headers: { 'content-type': 'application/json', 'x-admin-token': 'dev-admin-token' }, body: JSON.stringify(body) }).then((r) => r.json());
  let st;
  try {
    st = await shoppers(app, {
      clients, users, prefix: 'l',
      onProgress: (d) => {
        if (d === Math.floor(users / 3)) scaling.push(admin('/admin/scale', { instances: 7 }));
        if (d === Math.floor((2 * users) / 3)) scaling.push(admin('/admin/scale', { instances: 2 }));
      },
    });
    const steps = await Promise.all(scaling);
    if (steps.length !== 2 || steps[0].booted?.length !== 3 || steps[1].drained?.length !== 5) problem(`scaling: ${JSON.stringify(steps)}`);
    for (const [code, n] of Object.entries(st.byStatus)) if (code !== '200') problem(`${n} responses with status ${code}`);
    if (st.staleViews !== 0) problem(`${st.staleViews} cart reads missed an item the client had just added`);
    if (st.badCheckouts !== 0) problem(`${st.badCheckouts} checkouts did not order exactly the three items`);
    if (st.requests !== users * 9) problem(`requests ${st.requests}, want ${users * 9}`);
    if (st.instances.size !== 7) problem(`instances that answered: ${st.instances.size}, want 7`);
    const m = await (await fetch(`${app.url}/metrics`)).text();
    const appRoutes = ['login', 'cart_add', 'cart_get', 'product_get', 'checkout'];
    const counted = appRoutes.reduce((t, r) => t + metricSum(m, 'http_requests_total', { route: r }), 0);
    const want = [
      ['http_requests_total', { route: 'login', status: '200' }, users],
      ['http_requests_total', { route: 'cart_add', status: '200' }, users * 3],
      ['http_requests_total', { route: 'checkout', status: '200' }, users],
      ['session_lookups_total', { result: 'miss' }, 0],
      ['session_lookups_total', { result: 'hit' }, users * 7],
      ['lb_refused_total', {}, 0],
      ['requests_cut_total', {}, 0],
      ['instances_drained_total', {}, 5],
      ['instances', { state: 'ready' }, 2],
      ['store_errors_total', {}, 0],
    ];
    if (counted !== st.requests) problem(`http_requests_total over app routes = ${counted}, want ${st.requests}`);
    for (const [name, filter, value] of want) {
      const got = metricSum(m, name, filter);
      if (got !== value) problem(`${name}${JSON.stringify(filter)} = ${got}, want ${value}`);
    }
  } finally {
    await app.close();
  }

  // ---- stateful, 4 instances, same shoppers (the bug, on a real server) -----
  const bad = await startServer({ port: 0, mode: 'stateful', instances: 4, paymentMs: 5, trustForwardedFor: true, config: { rateLimit: 1000 } });
  let sf;
  try {
    sf = await shoppers(bad, { clients, users: statefulUsers, prefix: 's' });
    if (sf.loggedOut === 0) problem('the stateful run should log users out behind round robin');
  } finally {
    await bad.close();
  }
  return {
    clients, users, requests: st.requests, reqPerSec: Math.round(st.requests / st.sec),
    p50Ms: r2(percentile(st.ms, 50)), p95Ms: r2(percentile(st.ms, 95)), p99Ms: r2(percentile(st.ms, 99)),
    instancesSeen: st.instances.size, staleViews: st.staleViews, badCheckouts: st.badCheckouts,
    stateful: { users: statefulUsers, requests: sf.requests, loggedOut: sf.loggedOut, badCheckouts: sf.badCheckouts, unauthorizedPct: r2((100 * (sf.byStatus[401] ?? 0)) / sf.requests) },
    problems: [...problems, ...st.problems, ...sf.problems],
  };
}
