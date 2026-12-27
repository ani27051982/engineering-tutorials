/**
 * The whole stack over real HTTP on 127.0.0.1 (port 0): the facade, the
 * monolith, the two new services and the CDC replicator, with the rules
 * `make run` starts with.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import http from 'node:http';
import { after, before, describe, it } from 'node:test';
import { bucketOf } from '../../src/hash.js';
import { startStack } from '../../src/index.js';
import { stopServer } from '../../src/service.js';
import { metricSum } from '../../scripts/http-load.js';

let s;
const call = async (method, path, body, headers = {}) => {
  const h = { ...headers };
  let payload;
  if (body !== undefined) {
    payload = typeof body === 'string' ? body : JSON.stringify(body);
    h['content-type'] ??= 'application/json';
  }
  const res = await fetch(s.url + path, { method, headers: h, body: payload });
  const text = await res.text();
  let json = null;
  try {
    json = JSON.parse(text);
  } catch {
    json = text;
  }
  return { status: res.status, headers: res.headers, body: json };
};
const userIn = (inside) => {
  for (let i = 0; ; i++) if ((bucketOf(`u${i}`, 'orders:m1') < 1000) === inside) return `u${i}`;
};
const metrics = async () => (await call('GET', '/metrics')).body;

describe('facade over HTTP', () => {
  before(async () => {
    s = await startStack({ port: 0 });
  });
  after(async () => {
    await s.close();
  });

  it('GET /health answers with the rule version', async () => {
    const r = await call('GET', '/health');
    assert.equal(r.status, 200);
    assert.equal(r.body.status, 'ok');
    assert.equal(typeof r.body.ruleVersion, 'number');
  });

  it('routes a canary user to new and others to legacy, and says so', async () => {
    const inside = await call('GET', '/orders/o-0000042', undefined, { 'x-user-id': userIn(true) });
    const outside = await call('GET', '/orders/o-0000042', undefined, { 'x-user-id': userIn(false) });
    assert.deepEqual([inside.status, inside.headers.get('x-backend'), inside.body.servedBy], [200, 'new', 'orders-svc']);
    assert.deepEqual([outside.status, outside.headers.get('x-backend'), outside.body.servedBy], [200, 'legacy', 'legacy']);
    assert.equal(inside.body.id, outside.body.id);
    assert.equal(inside.headers.get('x-route'), 'orders_get');
    assert.ok(inside.headers.get('x-request-id'));
    assert.equal(inside.headers.get('x-applied-lsn'), null, 'internal headers stay inside');
  });

  it('PUT /admin/rules pins a tenant; POST /admin/rollback undoes it at once', async () => {
    const u = userIn(false);
    const pin = await call('PUT', '/admin/rules/orders_get', { tenants: { stark: 'new' } });
    assert.equal(pin.status, 200);
    const pinned = await call('GET', '/orders/o-0000042', undefined, { 'x-user-id': u, 'x-tenant-id': 'stark' });
    assert.equal(pinned.headers.get('x-backend'), 'new');
    assert.equal(pinned.headers.get('x-rule-version'), String(pin.body.version));
    const rb = await call('POST', '/admin/rollback', { scope: 'orders' });
    assert.equal(rb.status, 200);
    assert.equal(rb.body.routes.orders_get.percent, 0);
    const after = await call('GET', '/orders/o-0000042', undefined, { 'x-user-id': userIn(true), 'x-tenant-id': 'stark' });
    assert.equal(after.headers.get('x-backend'), 'legacy');
    assert.match(await metrics(), /facade_rollbacks_total\{reason="manual",scope="orders"\} 1/);
    await call('PUT', '/admin/rules/orders_get', { mode: 'canary', percent: 10, shadowPercent: 25, tenants: {} });
  });

  it('rejects bad rule changes', async () => {
    assert.equal((await call('PUT', '/admin/rules/orders_get', { percent: 150 })).status, 400);
    assert.equal((await call('PUT', '/admin/rules/orders_get', { colour: 'red' })).status, 400);
    assert.equal((await call('PUT', '/admin/rules/invoices', { mode: 'new' })).status, 400);
    assert.equal((await call('POST', '/admin/kill-switch', { on: 'yes' })).status, 400);
    assert.equal((await call('DELETE', '/admin/rules')).status, 405);
    const version = (await call('GET', '/admin/rules')).body.current.version;
    assert.equal((await call('POST', '/admin/rollback', { route: 'orders_get' })).status, 400, 'a misspelt scope does not roll everything back');
    assert.equal((await call('GET', '/admin/rules')).body.current.version, version);
  });

  it('the kill switch sends everything to legacy', async () => {
    assert.equal((await call('POST', '/admin/kill-switch', { on: true })).status, 200);
    const r = await call('GET', '/orders/o-0000042', undefined, { 'x-user-id': userIn(true) });
    assert.equal(r.headers.get('x-backend'), 'legacy');
    await call('POST', '/admin/kill-switch', { on: false });
    assert.equal((await call('GET', '/orders/o-0000042', undefined, { 'x-user-id': userIn(true) })).headers.get('x-backend'), 'new');
  });

  it('answers 404, 405, 415, 400 and 413 without reaching a backend', async () => {
    const sent = () => Object.values(s.pools).reduce((t, p) => t + p.sent, 0);
    const before = sent();
    assert.equal((await call('GET', '/invoices/1')).status, 404);
    assert.equal((await call('DELETE', '/orders/o-0000001')).status, 405);
    assert.equal((await call('POST', '/orders', 'hello', { 'content-type': 'text/plain' })).status, 415);
    assert.equal((await call('POST', '/orders', '{not json')).status, 400);
    // Bigger than the socket buffers: the client must still get to read the 413.
    for (let i = 0; i < 10; i++) assert.equal((await call('POST', '/orders', { pad: 'x'.repeat(200_000) })).status, 413);
    assert.equal(sent(), before);
  });

  it('a wrong order body is 400, an unknown customer 422 and an unknown order 404, from the backend', async () => {
    assert.equal((await call('POST', '/orders', { customerId: 'nobody' })).status, 400);
    assert.equal((await call('POST', '/orders', { customerId: 'c-00042', currency: 'USD', lines: [{ sku: ['SKU-7'], qty: 1, priceCents: 100 }] })).status, 400, 'a sku is text, not a list');
    assert.equal((await call('POST', '/orders', { customerId: 'c-99999', currency: 'USD', lines: [{ sku: 'SKU-7', qty: 1, priceCents: 100 }] })).status, 422);
    assert.equal((await call('GET', '/orders/o-0009999')).status, 404);
    assert.equal((await call('PUT', '/customers/c-00012', { firstName: '   ' })).status, 400);
    assert.equal((await call('PUT', '/customers/c-00012', { firstName: ' Ana ' })).body.firstName, 'Ana', 'trimmed as the ACL does');
  });

  it('a chunked body and headers of one connection do not travel to the backend', async () => {
    const u = new URL(s.url);
    const status = (method, path, headers, chunks = []) => new Promise((resolve, reject) => {
      const r = http.request({ host: u.hostname, port: u.port, method, path, headers }, (res) => {
        res.resume();
        res.on('end', () => resolve(res.statusCode));
      });
      r.on('error', reject);
      for (const c of chunks) r.write(c);
      r.end();
    });
    const body = JSON.stringify({ customerId: 'c-00042', currency: 'USD', lines: [{ sku: 'SKU-7', qty: 1, priceCents: 100 }] });
    assert.equal(await status('POST', '/orders', { 'content-type': 'application/json', 'transfer-encoding': 'chunked' }, [body.slice(0, 20), body.slice(20)]), 201);
    assert.equal(await status('GET', '/orders/o-0000042', { te: 'trailers', 'proxy-connection': 'keep-alive', trailer: 'x-sum', 'transfer-encoding': 'chunked' }), 200);
  });

  it('a repeated POST with its Idempotency-Key gets the first order back and no second charge', async () => {
    const order = { customerId: 'c-00042', currency: 'USD', lines: [{ sku: 'SKU-7', qty: 1, priceCents: 100 }] };
    const before = metricSum(await metrics(), 'effects_payment_charges_total');
    const first = await call('POST', '/orders', order, { 'idempotency-key': 'again-1' });
    const second = await call('POST', '/orders', order, { 'idempotency-key': 'again-1' });
    assert.deepEqual([second.status, second.body, second.headers.get('idempotent-replayed')], [201, first.body, 'true']);
    assert.equal(metricSum(await metrics(), 'effects_payment_charges_total') - before, 1);
  });

  it('POST /orders: 201 on legacy with a read-your-writes token, one charge', async () => {
    const before = metricSum(await metrics(), 'effects_payment_charges_total');
    const r = await call('POST', '/orders', { customerId: 'c-00042', currency: 'USD', lines: [{ sku: 'SKU-7', qty: 2, priceCents: 1250 }] }, { 'idempotency-key': 'it-1' });
    assert.equal(r.status, 201);
    assert.equal(r.body.totalCents, 2500);
    assert.equal(r.headers.get('x-backend'), 'legacy');
    assert.ok(Number(r.headers.get('x-min-lsn')) > 0);
    // Shadowed in dry-run mode: the new service computed an answer but charged nobody.
    for (let i = 0; i < 50 && s.shadower.inFlight > 0; i++) await new Promise((x) => setTimeout(x, 10));
    const text = await metrics();
    assert.equal(metricSum(text, 'effects_payment_charges_total') - before, 1);
    assert.equal(metricSum(text, 'effects_payment_charges_total', { by: 'orders-svc' }), 0);
  });

  it('a read with the token never sees data older than the user\'s write', async () => {
    await call('PUT', '/admin/rules/customers_get', { mode: 'new' });
    const w = await call('PUT', '/customers/c-00077', { email: 'fresh77@acme.example' });
    const token = w.headers.get('x-min-lsn');
    const r = await call('GET', '/customers/c-00077', undefined, { 'x-min-lsn': token });
    assert.equal(r.body.email, 'fresh77@acme.example');
    assert.ok(['legacy', 'new'].includes(r.headers.get('x-backend')));
    await call('POST', '/admin/rollback', { scope: 'customers_get' });
  });

  it('GET /admin/shadow reports compared answers per route; /admin/migration and /admin/verify report the data', async () => {
    for (let i = 1; i <= 20; i++) await call('GET', `/customers/c-${String(i).padStart(5, '0')}`);
    for (let i = 0; i < 50 && s.shadower.inFlight > 0; i++) await new Promise((x) => setTimeout(x, 10));
    const sh = await call('GET', '/admin/shadow');
    assert.ok(sh.body.routes.customers_get.match >= 20);
    assert.equal(sh.body.routes.customers_get.mismatch, 0);
    const m = await call('GET', '/admin/migration');
    assert.equal(m.status, 200);
    const v = await call('POST', '/admin/verify');
    assert.equal(v.status, 200);
  });

  it('when the new orders service is down, reads fall back to legacy and writes do not', async () => {
    await call('PUT', '/admin/rules/orders', { mode: 'new' });
    await stopServer(s.servers.orders);
    const r = await call('GET', '/orders/o-0000042');
    assert.deepEqual([r.status, r.headers.get('x-backend')], [200, 'legacy']);
    const before = metricSum(await metrics(), 'effects_payment_charges_total');
    const w = await call('POST', '/orders', { customerId: 'c-00042', currency: 'USD', lines: [{ sku: 'SKU-8', qty: 1, priceCents: 999 }] }, { 'idempotency-key': 'down-1' });
    assert.equal(w.status, 502, 'a write is never retried on the other system');
    const text = await metrics();
    assert.equal(metricSum(text, 'effects_payment_charges_total'), before);
    assert.ok(metricSum(text, 'facade_fallbacks_total', { route: 'orders_get' }) >= 1);
    assert.ok(metricSum(text, 'facade_backend_errors_total', { backend: 'new', kind: 'unavailable' }) >= 2);
  });
});

it('the server keeps an idle connection longer than a balancer does, so it never closes one under a request', async () => {
  const own = await startStack({ port: 0 });
  try {
    for (const url of [`${own.url}/health`]) {
      const res = await fetch(url);
      await res.arrayBuffer();
      assert.equal(res.headers.get('keep-alive'), 'timeout=65', 'a balancer usually keeps its connections for 60 s');
    }
  } finally {
    await own.close();
  }
});
