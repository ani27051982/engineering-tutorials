/**
 * A short real HTTP run against the service on 127.0.0.1 (a free port):
 *
 *   phase 1  shoppers fill a guest cart, sign in (merge), start a checkout
 *            and pay; some double-click pay, some resend the start with
 *            the same Idempotency-Key, some leave at the payment page,
 *            some pay with a declined card. Processor A loses responses
 *            and requests and answers 503 to part of the calls.
 *   phase 2  a flash rush: many shoppers at once on sku-flash (300 units
 *            in 16 buckets).
 *   then     faults off, everything shipped (captures), holds expired.
 *
 * Checked (never speed): nothing oversold, at most one order per
 * shopper (each shopper pays one checkout, however many times it clicks),
 * every authorization captured or voided, every order's event published,
 * no stock left held, and /metrics agrees with what the clients saw.
 *
 *   node scripts/http-load.js
 *
 * Author: Animesh Kumar Dubey
 */

import { fileURLToPath } from 'node:url';
import { mulberry32 } from '../src/clock.js';
import { percentile } from '../src/metrics.js';
import { startServer } from '../src/index.js';

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));
const ADMIN = 'load-test-admin';

/**
 * @param {object} [o]
 * @param {number} [o.shoppers] phase 1
 * @param {number} [o.flashShoppers] phase 2
 * @param {number} [o.concurrency]
 * @param {number} [o.seed]
 */
export async function httpLoad({ shoppers = 240, flashShoppers = 600, concurrency = 24, seed = 7 } = {}) {
  const app = await startServer({
    port: 0, adminToken: ADMIN, backgroundMs: 100,
    options: { paymentTimeoutMs: 250, reservationTtlMs: 1500, slots: 256 },
    latency: { payMs: () => 15, relayDelayMs: 10 },
  });
  const rng = mulberry32(seed);
  const problems = [];
  const lat = [];
  const steps = { start: [], pay: [] };
  let requests = 0;
  const statusCount = {};
  const call = async (method, path, { user, guest, key, body, admin, last } = {}) => {
    const h = {};
    if (body) h['content-type'] = 'application/json';
    if (user) h['x-user-id'] = user;
    if (guest) h['x-guest-id'] = guest;
    if (key) h['idempotency-key'] = key;
    if (admin) h['x-admin-token'] = ADMIN;
    if (last) h['x-last-order-id'] = last;
    const t0 = performance.now();
    const res = await fetch(app.url + path, { method, headers: h, body: body ? JSON.stringify(body) : undefined });
    const text = await res.text();
    const ms = performance.now() - t0;
    lat.push(ms);
    requests++;
    statusCount[res.status] = (statusCount[res.status] ?? 0) + 1;
    if (!res.headers.get('x-request-id')) problems.push(`${method} ${path}: no X-Request-Id`);
    let json = null;
    try {
      json = JSON.parse(text);
    } catch {
      json = text;
    }
    return { status: res.status, body: json, ms };
  };
  const pool = async (n, fn) => {
    let next = 0;
    await Promise.all(Array.from({ length: Math.min(concurrency, n) }, async () => {
      while (next < n) await fn(next++);
    }));
  };

  /** Pays, following IN_PROGRESS by polling the checkout. Returns the final state. */
  const pay = async (user, checkoutId, card) => {
    const r = await call('POST', `/checkout/${checkoutId}/pay`, { user, body: { card } });
    steps.pay.push(r.ms);
    if (r.status !== 409 || r.body?.error !== 'IN_PROGRESS') return r;
    for (let i = 0; i < 100; i++) {
      await sleep(30);
      const s = await call('GET', `/checkout/${checkoutId}`, { user });
      if (s.body?.state !== 'paying') return { status: s.body?.state === 'done' ? 200 : 409, body: s.body, polled: true };
    }
    return r;
  };

  const users = new Map(); // user -> {orders: Set, keys}
  const shopper = async (i, flash) => {
    const user = flash ? `f${i}` : `s${i}`;
    const guest = `g-${user}`;
    const u = { paidOrderIds: new Set(), started: 0 };
    users.set(user, u);
    const r = rng();
    if (flash) {
      await call('POST', '/cart/items', { user, body: { sku: 'sku-flash', qty: 1 } });
    } else {
      const skus = ['sku-tee', 'sku-socks', 'sku-mug', 'sku-cap', 'sku-bottle', 'sku-hoodie', 'sku-lamp'];
      await call('POST', '/cart/items', { guest, body: { sku: skus[Math.floor(rng() * skus.length)], qty: 1 + Math.floor(rng() * 3) } });
      if (rng() < 0.5) await call('POST', '/cart/items', { user, body: { sku: skus[Math.floor(rng() * skus.length)], qty: 1 } });
      const m = await call('POST', '/cart/merge', { user, body: { guestId: guest } });
      if (m.status !== 200) problems.push(`merge ${user}: ${m.status}`);
    }
    const key = `key-${user}-1`;
    const body = { address: { region: ['NY', 'CA', 'TX', 'OR'][i % 4], zip: '10001' }, promoCodes: rng() < 0.3 ? ['SAVE10'] : [] };
    let st = await call('POST', '/checkout', { user, key, body });
    steps.start.push(st.ms);
    if (st.status === 503) {
      await sleep(50);
      st = await call('POST', '/checkout', { user, key, body });
    }
    if (st.status !== 201 && st.status !== 200) {
      if (!(st.status === 409 && ['OUT_OF_STOCK', 'EMPTY_CART'].includes(st.body?.error))) problems.push(`start ${user}: ${st.status} ${JSON.stringify(st.body).slice(0, 120)}`);
      return;
    }
    u.started++;
    if (!flash && r < 0.1) {
      // A resent start (lost response): same key, same checkout.
      const again = await call('POST', '/checkout', { user, key, body });
      if (again.body?.checkoutId !== st.body.checkoutId) problems.push(`resent start ${user}: another checkout`);
    }
    if (r > 0.9) return; // leaves at the payment page: the hold expires
    const card = rng() < 0.03 ? 'declined' : 'ok';
    const clicks = !flash && r < 0.25 ? 2 : 1;
    const rs = await Promise.all(Array.from({ length: clicks }, () => pay(user, st.body.checkoutId, card)));
    for (const p of rs) if (p.status === 200 && p.body?.orderId) u.paidOrderIds.add(p.body.orderId);
    if (u.paidOrderIds.size > 1) problems.push(`${user}: ${u.paidOrderIds.size} different orders from one checkout`);
    // Read-your-writes: "my orders" right after paying, with the last order id.
    const [orderId] = u.paidOrderIds;
    if (orderId) {
      const mine = await call('GET', '/orders', { user, last: orderId });
      if (!mine.body?.orders?.includes(orderId)) problems.push(`${user}: my orders misses ${orderId}`);
    }
  };

  const t0 = performance.now();
  await call('POST', '/admin/faults', { admin: true, body: { provider: 'A', lostResponse: 0.05, lostRequest: 0.03, error: 0.05 } });
  await pool(shoppers, (i) => shopper(i, false));
  await call('POST', '/admin/faults', { admin: true, body: { provider: 'A' } });
  await pool(flashShoppers, (i) => shopper(i, true));
  const elapsed = (performance.now() - t0) / 1000;

  // Settle: ship everything (captures), let unknown payments finish their
  // voids and abandoned holds expire.
  await call('POST', '/admin/ship', { admin: true });
  let audit;
  for (let i = 0; i < 60; i++) {
    await sleep(100);
    audit = (await call('GET', '/admin/audit', { admin: true })).body;
    if (audit.heldUnits === 0 && audit.openAuths === 0 && audit.outboxPending === 0) break;
    if (i % 10 === 9) await call('POST', '/admin/ship', { admin: true });
  }
  const metrics = (await call('GET', '/metrics')).body;
  await app.close();

  // Invariants.
  if (audit.oversold !== 0) problems.push(`oversold ${audit.oversold}`);
  if (audit.openAuths !== 0) problems.push(`${audit.openAuths} authorizations neither captured nor voided`);
  if (audit.heldUnits !== 0) problems.push(`${audit.heldUnits} units still held`);
  if (audit.lostEvents !== 0 || audit.outboxPending !== 0) problems.push(`events: ${audit.lostEvents} lost, ${audit.outboxPending} pending`);
  if (audit.shippedTwice !== 0) problems.push(`${audit.shippedTwice} shipments twice`);
  const ordersSeen = [...users.values()].reduce((t, u) => t + u.paidOrderIds.size, 0);
  const flashSold = [...users.entries()].filter(([k, u]) => k.startsWith('f') && u.paidOrderIds.size).length;
  if (flashSold > 300) problems.push(`flash: ${flashSold} orders for 300 units`);
  const metric = (name, label = '') => {
    const line = String(metrics).split('\n').find((l) => l.startsWith(`${name}${label} `) || l.startsWith(`${name}${label}{`) && !label);
    return line ? Number(line.split(' ').pop()) : NaN;
  };
  const ordered = metric('checkout_funnel_total', '{stage="ordered"}');
  if (ordered !== audit.funnel.ordered) problems.push(`metrics: ordered ${ordered} vs ${audit.funnel.ordered}`);
  if (ordered !== ordersSeen) problems.push(`orders: clients saw ${ordersSeen}, server made ${ordered}`);
  if (metric('inventory_oversold_units') !== 0) problems.push('metrics: oversold gauge not 0');

  const r2 = (x) => Math.round(x * 100) / 100;
  return {
    shoppers, flashShoppers, concurrency, requests, reqPerSec: Math.round(requests / elapsed), seconds: r2(elapsed),
    p50Ms: r2(percentile(lat, 50)), p95Ms: r2(percentile(lat, 95)), p99Ms: r2(percentile(lat, 99)),
    startP99Ms: r2(percentile(steps.start, 99)), payP99Ms: r2(percentile(steps.pay, 99)),
    orders: ordered, flashSold, oversold: audit.oversold, openAuths: audit.openAuths, heldUnits: audit.heldUnits, lostEvents: audit.lostEvents,
    statusQueries: audit.payments.statusQueries, fallbacks: audit.payments.fallbacks, voids: audit.payments.voids, captures: audit.payments.captures,
    compensations: Object.values(audit.compensations).reduce((a, b) => a + b, 0), statuses: statusCount, problems,
  };
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const r = await httpLoad();
  console.log(JSON.stringify({ ...r, problems: r.problems.slice(0, 10) }, null, 2));
  process.exit(r.problems.length ? 1 : 0);
}
