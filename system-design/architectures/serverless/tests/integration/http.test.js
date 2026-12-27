/**
 * The HTTP front door on a real port (port 0) with real timers.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import net from 'node:net';
import { after, before, describe, it } from 'node:test';
import { startServer } from '../../src/index.js';
import { metricSum } from '../../scripts/http-load.js';

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));
const admin = { 'x-admin-token': 'dev-admin-token' };

describe('HTTP API', () => {
  let s;
  const call = async (method, path, body, headers = {}) => {
    const res = await fetch(s.url + path, { method, headers: { 'content-type': 'application/json', ...headers }, body: body === undefined ? undefined : JSON.stringify(body) });
    const text = await res.text();
    return { status: res.status, headers: res.headers, text, json: text.startsWith('{') ? JSON.parse(text) : null };
  };
  const until = async (fn, ms = 5000) => {
    const end = Date.now() + ms;
    while (Date.now() < end) {
      const v = await fn();
      if (v) return v;
      await sleep(20);
    }
    return null;
  };

  before(async () => {
    s = await startServer({ port: 0 });
  });
  after(async () => {
    await s.close();
  });

  it('answers a product read, cold first and warm after, with platform headers', async () => {
    const a = await call('GET', '/api/products/p-0007', undefined, { 'x-request-id': 'it-cold-1' });
    assert.equal(a.status, 200);
    assert.equal(a.json.id, 'p-0007');
    assert.equal(a.headers.get('x-request-id'), 'it-cold-1');
    assert.equal(a.headers.get('x-cold-start'), 'true');
    assert.ok(Number(a.headers.get('x-init-duration-ms')) > 0);
    const b = await call('GET', '/api/products/p-0007');
    assert.equal(b.headers.get('x-cold-start'), 'false');
    assert.equal(b.headers.get('x-init-duration-ms'), '0');
  });

  it('returns 404 for an unknown product, 400 for a bad id, 404 and 405 for routes', async () => {
    assert.equal((await call('GET', '/api/products/p-9999')).status, 404);
    assert.equal((await call('GET', '/api/products/..%2Fetc')).status, 400);
    assert.equal((await call('GET', '/nope')).status, 404);
    assert.equal((await call('DELETE', '/api/orders')).status, 405);
  });

  it('creates an order once: a repeated POST answers 200 with the same order, and the card is charged once', async () => {
    const body = { orderId: 'it-order-1', customerId: 'c-1', items: [{ sku: 'p-0001', qty: 2 }] };
    const a = await call('POST', '/api/orders', body);
    const b = await call('POST', '/api/orders', body);
    assert.equal(a.status, 201);
    assert.equal(b.status, 200);
    assert.equal(b.json.replayed, true);
    const p = await until(async () => {
      const r = (await call('GET', '/payments/it-order-1')).json;
      return r.charges === 1 && (await call('GET', '/health')).json.payments.depth === 0 ? r : null;
    });
    assert.ok(p, 'charged once and the queue drained');
    assert.equal((await call('GET', '/payments/it-order-1')).json.charges, 1);
  });

  it('rejects an invalid order with 400 and the problems', async () => {
    const r = await call('POST', '/api/orders', { orderId: 'x', items: [] });
    assert.equal(r.status, 400);
    assert.ok(r.json.problems.length >= 2);
  });

  it('invokes asynchronously with X-Invocation-Type: Event (202), and the event runs', async () => {
    const r = await call('POST', '/functions/notify/invocations', { orderId: 'it-async-1' }, { 'x-invocation-type': 'Event', 'x-request-id': 'it-async-1' });
    assert.equal(r.status, 202);
    const lines = await until(async () => {
      const l = await call('GET', '/logs/it-async-1');
      return l.status === 200 && l.json.lines.some((x) => x.msg === 'REPORT') ? l.json.lines : null;
    });
    assert.ok(lines);
    assert.equal(lines.find((x) => x.msg === 'REPORT').source, 'async');
  });

  it('throttles with 429 and Retry-After when reserved concurrency is used up', async () => {
    assert.equal((await call('PUT', '/functions/validate-order/concurrency', { reserved: 1 })).status, 401);
    assert.equal((await call('PUT', '/functions/validate-order/concurrency', { reserved: 1 }, admin)).status, 200);
    assert.equal((await call('PUT', '/functions/validate-order/fault', { extraMs: 500 }, admin)).status, 200);
    const rs = await Promise.all([1, 2, 3].map(() => call('POST', '/functions/validate-order/invocations', { orderId: 'ord-x', customerId: 'c', items: [{ sku: 'p-0001', qty: 1 }] })));
    const statuses = rs.map((r) => r.status).sort();
    assert.deepEqual(statuses, [200, 429, 429]);
    const t = rs.find((r) => r.status === 429);
    assert.equal(t.headers.get('retry-after'), '1');
    assert.equal(t.json.reason, 'function');
    await call('PUT', '/functions/validate-order/fault', { extraMs: 0 }, admin);
    assert.equal((await call('PUT', '/functions/validate-order/concurrency', { reserved: 5000 }, admin)).status, 400);
  });

  it('answers 504 when a function times out', async () => {
    await call('PUT', '/functions/notify/fault', { extraMs: 4000 }, admin);
    const r = await call('POST', '/functions/notify/invocations', { orderId: 'it-slow' });
    assert.equal(r.status, 504);
    await call('PUT', '/functions/notify/fault', { extraMs: 0 }, admin);
  });

  it('runs a checkout workflow and reports it', async () => {
    const r = await call('POST', '/api/checkout', { orderId: 'it-wf-1', customerId: 'c', items: [{ sku: 'p-0003', qty: 1 }, { sku: 'p-0004', qty: 1 }] });
    assert.equal(r.status, 202);
    const v = await until(async () => {
      const x = (await call('GET', r.json.links.self)).json;
      return x.status !== 'RUNNING' ? x : null;
    });
    assert.equal(v.status, 'SUCCEEDED');
    assert.equal(v.transitions, 6);
    assert.equal((await call('GET', '/api/checkout/nope')).status, 404);
  });

  it('describes functions, queues and the DLQs, and serves health and metrics', async () => {
    const f = (await call('GET', '/functions')).json;
    assert.ok(f.functions.some((x) => x.name === 'charge'));
    assert.equal((await call('GET', '/functions/charge')).json.name, 'charge');
    const q = (await call('GET', '/queues/payments')).json;
    assert.equal(q.partitions, 4);
    const d = (await call('GET', '/dlq')).json;
    assert.ok('async' in d && 'payments' in d);
    const h = (await call('GET', '/health')).json;
    assert.equal(h.status, 'ok');
    assert.equal(h.db.max, 100);
    const m = await call('GET', '/metrics');
    assert.match(m.headers.get('content-type'), /text\/plain/);
    assert.ok(metricSum(m.text, 'http_requests_total', { route: 'api_products' }) >= 2);
    assert.ok(metricSum(m.text, 'function_throttles_total', { function: 'validate-order', reason: 'function' }) >= 2);
  });

  it('finds the log lines of a request id and refuses an unsafe one', async () => {
    const r = await call('GET', '/logs/it-cold-1');
    assert.equal(r.status, 200);
    assert.ok(r.json.lines.some((l) => l.msg === 'REPORT' && l.coldStart === true));
    assert.equal((await call('GET', '/logs/a%20b')).status, 400);
  });

  it('bug_parallel_step_logs_cannot_be_fetched: every invocation of a workflow can be looked up by its request id', async () => {
    // The longest id a client may send, so the ids made from it are the longest too.
    const rid = 'w'.repeat(64);
    const r = await call('POST', '/api/checkout', { orderId: 'it-wf-logs', customerId: 'c', items: [{ sku: 'p-0005', qty: 1 }, { sku: 'p-0006', qty: 1 }] }, { 'x-request-id': rid });
    await until(async () => (await call('GET', r.json.links.self)).json.status !== 'RUNNING');
    const ids = s.logStore.lines.map((l) => JSON.parse(l.line)).filter((l) => l.msg === 'REPORT' && l.requestId.startsWith(`exec-${rid}.`)).map((l) => l.requestId);
    assert.equal(ids.length, 5, 'validate, two reservations, charge, notify');
    assert.equal(ids.filter((id) => id.includes('Reserve')).length, 2);
    for (const id of ids) {
      const l = await call('GET', `/logs/${encodeURIComponent(id)}`);
      assert.equal(l.status, 200, id);
      assert.equal(l.json.lines[0].requestId, id);
      assert.match(id, /^[A-Za-z0-9._:-]+$/, 'and typed into a shell or a URL as it is');
    }
  });

  it('bug_admin_answers_carry_no_request_id: every answer has X-Request-Id, and an admin change can be found in the logs', async () => {
    const paths = ['/functions', '/functions/charge', '/functions/nope', '/queues/payments', '/queues/nope', '/dlq', '/payments/none', '/logs/nope', '/health', '/metrics', '/nope'];
    for (const p of paths) assert.equal((await call('GET', p, undefined, { 'x-request-id': 'it-rid-1' })).headers.get('x-request-id'), 'it-rid-1', p);
    for (const [headers, body, status] of [[{}, {}, 401], [admin, { extraMs: -1 }, 400], [admin, { extraMs: 0 }, 200]]) {
      const r = await call('PUT', '/functions/report/fault', body, { ...headers, 'x-request-id': `it-admin-${status}` });
      assert.equal(r.status, status);
      assert.equal(r.headers.get('x-request-id'), `it-admin-${status}`);
      assert.equal((await call('GET', `/logs/it-admin-${status}`)).json.lines[0].route, 'admin');
    }
  });

  it('bug_checkout_posted_twice_runs_twice: a client that retries POST /api/checkout gets the execution that is already there', async () => {
    const body = { orderId: 'it-wf-twice', customerId: 'c', items: [{ sku: 'p-0008', qty: 1 }] };
    const [a, b] = [await call('POST', '/api/checkout', body), await call('POST', '/api/checkout', body)];
    assert.equal(a.status, 202);
    assert.equal(b.status, 200);
    assert.equal(b.json.executionId, a.json.executionId);
    assert.equal(b.json.replayed, true);
  });
});

it('the server keeps an idle connection longer than a balancer does, so it never closes one under a request', async () => {
  const own = await startServer({ port: 0 });
  try {
    for (const url of [`${own.url}/metrics`]) {
      const res = await fetch(url);
      await res.arrayBuffer();
      assert.equal(res.headers.get('keep-alive'), 'timeout=65', 'a balancer usually keeps its connections for 60 s');
    }
  } finally {
    await own.close();
  }
});

/** The raw request line, because fetch cleans up odd targets. */
function rawStatus(url, target) {
  const { hostname, port } = new URL(url);
  return new Promise((resolve, reject) => {
    const socket = net.connect(port, hostname, () => socket.write(`GET ${target} HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n`));
    let text = '';
    socket.on('data', (d) => { text += d; });
    socket.on('error', reject);
    socket.on('close', () => resolve(Number(text.split(' ')[1])));
  });
}

it('a request target that is not a URL gets an answer and the server keeps running', { timeout: 20_000 }, async () => {
  const own = await startServer({ port: 0 });
  try {
    assert.equal(await rawStatus(own.url, '//'), 404);
    assert.equal(await rawStatus(own.url, 'http://'), 400);
    assert.equal(await rawStatus(own.url, '/logs/%zz'), 400);
    assert.equal((await fetch(`${own.url}/health`)).status, 200);
  } finally {
    await own.close();
  }
});

it('an empty admin token opens nothing', async () => {
  const own = await startServer({ port: 0, adminToken: '' });
  try {
    const res = await fetch(`${own.url}/functions/catalog/fault`, { method: 'PUT', headers: { 'x-admin-token': '', 'content-type': 'application/json' }, body: '{}' });
    assert.equal(res.status, 401);
  } finally {
    await own.close();
  }
});
