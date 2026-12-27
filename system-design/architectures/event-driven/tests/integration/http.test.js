/**
 * The HTTP API over real sockets (port 0): orders, read-your-own-writes,
 * flows rebuilt from logs, metrics, health and the admin endpoints.
 *
 * @author Animesh Kumar Dubey
 */

import assert from 'node:assert/strict';
import http from 'node:http';
import { after, before, test } from 'node:test';
import { setTimeout as sleep } from 'node:timers/promises';
import { startServer } from '../../src/index.js';
import { order } from '../helpers.js';

let app;
before(async () => {
  app = await startServer({ port: 0, ryowWaitMs: 20, adminToken: 'test-token' });
});
after(() => app.close());

const req = async (method, path, { body, headers = {} } = {}) => {
  const res = await fetch(app.url + path, {
    method, headers: { ...(body ? { 'content-type': 'application/json' } : {}), ...headers }, body: body === undefined ? undefined : typeof body === 'string' ? body : JSON.stringify(body),
  });
  const text = await res.text();
  let json = null;
  try {
    json = JSON.parse(text);
  } catch {
    // metrics are text
  }
  return { status: res.status, headers: res.headers, json, text };
};
const admin = (path, body = {}) => req('POST', path, { body, headers: { 'x-admin-token': 'test-token' } });

/** A GET with the target sent as it is (fetch would normalise it). */
const rawGet = (path) => new Promise((resolve, reject) => {
  const { hostname, port } = new URL(app.url);
  const r = http.get({ hostname, port, path, timeout: 5000 }, (res) => {
    let text = '';
    res.on('data', (d) => (text += d));
    res.on('end', () => resolve({ status: res.statusCode, json: JSON.parse(text) }));
  });
  r.on('timeout', () => r.destroy(new Error('no answer')));
  r.on('error', reject);
});

/** Polls until `fn` returns a truthy value (at most `tries` x 10 ms). */
async function until(fn, tries = 500) {
  for (let i = 0; i < tries; i++) {
    const v = await fn();
    if (v) return v;
    await sleep(10);
  }
  throw new Error('condition not met');
}

test('GET /health answers ok with the groups', async () => {
  const r = await req('GET', '/health');
  assert.equal(r.status, 200);
  assert.equal(r.json.status, 'ok');
  assert.equal(r.json.partitions, 8);
  assert.equal(r.json.groups.payment.members, 4);
});

test('POST /orders answers 201 with Location, correlation id and version 1', async () => {
  const r = await req('POST', '/orders', { body: order({ city: 'London' }), headers: { 'x-correlation-id': 'it-post-1' } });
  assert.equal(r.status, 201);
  assert.match(r.headers.get('location'), /^\/orders\/ord-[0-9a-z]+$/);
  assert.equal(r.headers.get('x-correlation-id'), 'it-post-1');
  assert.equal(r.headers.get('x-order-version'), '1');
  assert.equal(r.json.currency, 'GBP');
  assert.equal(r.json.total, 19);
  assert.equal(r.json.links.flow, '/flows/it-post-1');
});

test('POST /orders rejects bad input with 400 and the problems', async () => {
  const r = await req('POST', '/orders', { body: order({ city: 'Atlantis', items: [{ sku: 'x', qty: 0, price: 1 }] }) });
  assert.equal(r.status, 400);
  assert.equal(r.json.problems.length, 2);
  const bad = await req('POST', '/orders', { body: '{not json' });
  assert.equal(bad.status, 400);
});

test('POST /orders with an Idempotency-Key: a repeat gets the first answer, another body 422, a bad key 400', async () => {
  const post = (body, key, extra = {}) => req('POST', '/orders', { body, headers: { 'idempotency-key': key, ...extra } });
  const first = await post(order(), 'it-key-1', { 'x-correlation-id': 'it-key-flow' });
  assert.equal(first.status, 201);
  assert.equal(first.headers.get('idempotent-replayed'), null);
  const again = await post(order(), 'it-key-1', { 'x-correlation-id': 'it-key-other' });
  assert.equal(again.status, 201);
  assert.equal(again.text, first.text, 'the same bytes');
  for (const h of ['location', 'x-correlation-id', 'x-order-version']) assert.equal(again.headers.get(h), first.headers.get(h), h);
  assert.equal(again.headers.get('idempotent-replayed'), 'true');
  const other = await post(order({ city: 'Paris' }), 'it-key-1');
  assert.equal(other.status, 422);
  assert.deepEqual(other.json, { error: 'this Idempotency-Key was used with another body' });
  for (const key of ['', 'has space', 'x'.repeat(65)]) {
    const bad = await post(order(), key);
    assert.equal(bad.status, 400, JSON.stringify(key));
    assert.deepEqual(bad.json.problems, ['Idempotency-Key must be 1 to 64 letters, digits, ., _, : or -']);
  }
});

test('a POST that failed does not use up its Idempotency-Key', async () => {
  const post = (body) => req('POST', '/orders', { body, headers: { 'idempotency-key': 'it-key-2' } });
  assert.equal((await post(order({ city: 'Atlantis' }))).status, 400);
  const producer = app.sys.producers.order;
  const publish = producer.publish;
  producer.publish = () => {
    throw new Error('broker not reachable');
  };
  try {
    assert.equal((await post(order())).status, 500);
  } finally {
    producer.publish = publish;
  }
  const ok = await post(order());
  assert.equal(ok.status, 201);
  assert.equal(ok.headers.get('idempotent-replayed'), null);
});

for (const [style, flow] of [['state', 'choreography'], ['notification', 'choreography'], ['state', 'orchestration']]) {
  test(`20 equal POSTs at once with one Idempotency-Key make one order and one charge (${style}, ${flow})`, async () => {
    const other = await startServer({ port: 0, style, flow });
    try {
      const answers = await Promise.all(Array.from({ length: 20 }, async () => {
        const res = await fetch(`${other.url}/orders`, { method: 'POST', headers: { 'content-type': 'application/json', 'idempotency-key': 'double-click' }, body: JSON.stringify(order()) });
        return { status: res.status, replayed: res.headers.get('idempotent-replayed'), body: await res.text() };
      }));
      assert.ok(answers.every((a) => a.status === 201));
      assert.equal(new Set(answers.map((a) => a.body)).size, 1, 'one answer for all');
      assert.equal(answers.filter((a) => a.replayed === 'true').length, 19);
      const { orderId } = JSON.parse(answers[0].body);
      await until(() => other.sys.view.get(orderId)?.status === 'DELIVERED');
      await until(() => Object.values(other.sys.lags()).every((n) => n === 0));
      assert.equal(other.sys.services.order.orders.size, 1);
      assert.equal(other.sys.services.payment.stats.authorized, 1);
      assert.deepEqual([other.sys.published().events, other.sys.published().commands], [6, flow === 'orchestration' ? 3 : 0]);
      const metrics = await (await fetch(`${other.url}/metrics`)).text();
      assert.match(metrics, /^idempotency_replays_total 19$/m);
    } finally {
      await other.close();
    }
  });
}

test('the order reaches DELIVERED in the read model and the flow is rebuilt from logs', async () => {
  const p = await req('POST', '/orders', { body: order(), headers: { 'x-correlation-id': 'it-flow-1' } });
  const id = p.json.orderId;
  const flow = await until(async () => {
    const f = await req('GET', '/flows/it-flow-1');
    return f.status === 200 && f.json.complete ? f.json : null;
  });
  assert.ok(['DELIVERED', 'CANCELLED'].includes(flow.outcome));
  for (let i = 1; i < flow.steps.length; i++) assert.equal(flow.steps[i].causationId, flow.steps[i - 1].eventId);
  const o = await until(async () => {
    const g = await req('GET', `/orders/${id}`);
    return g.status === 200 && ['DELIVERED', 'CANCELLED'].includes(g.json.status) ? g : null;
  });
  assert.equal(o.headers.get('x-read-source'), 'read-model');
  assert.equal(o.json.correlationId, 'it-flow-1');
});

test('GET /orders and /flows validate ids and answer 404 for unknown ones', async () => {
  assert.equal((await req('GET', '/orders/not-an-id')).status, 400);
  assert.equal((await req('GET', '/orders/ord-zzzzzz')).status, 404);
  assert.equal((await req('GET', '/orders/ord-zzzzzz', { headers: { 'x-min-version': '1' } })).status, 404);
  assert.equal((await req('GET', '/orders/ord-000001?minVersion=9')).status, 400);
  assert.equal((await req('GET', '/flows/never-seen')).status, 404);
  assert.equal((await req('GET', '/flows/bad%0Aid')).status, 400);
  assert.equal((await req('GET', '/flows/%')).status, 400);
  assert.equal((await req('GET', '/nowhere')).status, 404);
});

test('a request target that is not a URL gets 400 and the server keeps running', async () => {
  const r = await rawGet('//');
  assert.equal(r.status, 400);
  assert.deepEqual(r.json, { error: 'bad request target' });
  assert.equal((await req('GET', '/health')).status, 200);
});

test('the server keeps an idle connection longer than a balancer does, so it never closes one under a request', async () => {
  const res = await fetch(`${app.url}/health`);
  await res.arrayBuffer();
  assert.equal(res.headers.get('keep-alive'), 'timeout=65', 'a balancer usually keeps its connections for 60 s');
});

test('read your own write: with the view paused, no token gives 404, X-Min-Version falls back to the write model', async () => {
  await admin('/admin/consumers/view/pause');
  try {
    const p = await req('POST', '/orders', { body: order() });
    const id = p.json.orderId;
    assert.equal((await req('GET', `/orders/${id}`)).status, 404);
    const w = await req('GET', `/orders/${id}`, { headers: { 'x-min-version': p.headers.get('x-order-version') } });
    assert.equal(w.status, 200);
    assert.equal(w.headers.get('x-read-source'), 'write-model');
    assert.equal(w.json.status, 'PLACED');
    const later = await req('GET', `/orders/${id}`, { headers: { 'x-min-version': '6' } });
    assert.equal(later.status, 503);
    assert.equal(later.headers.get('retry-after'), '1');
  } finally {
    await admin('/admin/consumers/view/resume');
  }
});

test('admin endpoints need the token', async () => {
  assert.equal((await req('POST', '/admin/replay')).status, 401);
  assert.equal((await req('POST', '/admin/replay', { headers: { 'x-admin-token': 'wrong' } })).status, 401);
  assert.equal((await admin('/admin/nothing')).status, 404);
  assert.equal((await admin('/admin/order-api', { down: 'yes' })).status, 400);
  assert.equal((await admin('/admin/order-api', 'null')).status, 400);
  assert.equal((await admin('/admin/consumers/constructor/pause')).status, 404);
});

test('an empty admin token opens nothing', async () => {
  const other = await startServer({ port: 0, adminToken: '' });
  try {
    const res = await fetch(`${other.url}/admin/replay`, { method: 'POST', headers: { 'x-admin-token': '' } });
    assert.equal(res.status, 401);
  } finally {
    await other.close();
  }
});

test('replay rebuilds analytics from the log and matches the live projection', async () => {
  for (let i = 0; i < 20; i++) await req('POST', '/orders', { body: order({ customerId: `c-r${i}` }) });
  await until(async () => (await req('GET', '/health')).json.groups.analytics.lag === 0);
  const r = await admin('/admin/replay');
  assert.equal(r.status, 200);
  assert.equal(r.json.matchesLive, true);
  assert.ok(r.json.events > 20);
});

test('GET /metrics exposes lag, publishes and HTTP counters', async () => {
  const r = await req('GET', '/metrics');
  assert.equal(r.status, 200);
  assert.match(r.headers.get('content-type'), /^text\/plain; version=0\.0\.4/);
  assert.match(r.text, /^consumer_lag_events\{group="payment"\} \d+$/m);
  assert.match(r.text, /^events_published_total\{topic="orders"\} \d+$/m);
  assert.match(r.text, /^http_requests_total\{route="orders_post",status="201"\} \d+$/m);
  assert.match(r.text, /^read_your_writes_total\{source="write_model"\} [1-9]\d*$/m);
});

test('GET /analytics returns the business counters', async () => {
  const r = await req('GET', '/analytics');
  assert.equal(r.status, 200);
  assert.ok(r.json.orders > 0);
  assert.ok('EUR' in r.json.valueCents);
});
