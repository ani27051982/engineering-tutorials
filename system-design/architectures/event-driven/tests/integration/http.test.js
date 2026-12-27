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
