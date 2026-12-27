/**
 * The HTTP API on a real server (127.0.0.1, port 0, real timers, tier
 * delays scaled by 0.01). Waits poll the server's state; nothing asserts
 * on wall-clock speed.
 *
 * Author: Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import http from 'node:http';
import { createInterface } from 'node:readline';
import { after, before, describe, it } from 'node:test';
import { fileURLToPath } from 'node:url';
import { startServer } from '../../src/index.js';
import { metricSum } from '../../scripts/http-load.js';

const TOKEN = 'dev-admin-token';
let app;
const lines = [];

before(async () => {
  app = await startServer({ port: 0, tierScale: 0.01, logSink: (l) => lines.push(JSON.parse(l)) });
});
after(async () => {
  await app.close();
});

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));
async function waitFor(fn, what, ms = 10_000) {
  const until = performance.now() + ms;
  for (;;) {
    const v = await fn();
    if (v) return v;
    if (performance.now() > until) throw new Error(`timed out waiting for ${what}`);
    await sleep(10);
  }
}
const post = async (path, body, headers = {}) => {
  const res = await fetch(app.url + path, { method: 'POST', headers: { 'content-type': 'application/json', ...headers }, body: typeof body === 'string' ? body : JSON.stringify(body) });
  return { status: res.status, body: await res.json(), headers: res.headers };
};
const get = async (path, headers = {}) => {
  const res = await fetch(app.url + path, { headers });
  const type = res.headers.get('content-type') ?? '';
  return { status: res.status, body: type.includes('json') ? await res.json() : await res.text(), headers: res.headers };
};
const created = (id, o = {}) => ({ orderId: id, type: 'OrderCreated', seq: 1, warehouse: 'w-1', items: [{ sku: 'sku-1', quantity: 1 }], ...o });

describe('HTTP API', () => {
  it('GET /health answers with the pipeline shape', async () => {
    const r = await get('/health');
    assert.equal(r.status, 200);
    assert.equal(r.body.status, 'ok');
    assert.equal(r.body.strategy, 'retry-topics');
    assert.deepEqual(r.body.tiers, ['5s', '1m', '10m']);
    assert.deepEqual(r.body.breakers, { storm: 'closed', downstream: 'closed' });
  });

  it('POST /orders publishes (202) and echoes the request id; the consumer applies it', async () => {
    const r = await post('/orders', created('ord-h1'), { 'x-request-id': 'req-h1' });
    assert.equal(r.status, 202);
    assert.equal(r.body.requestId, 'req-h1');
    assert.equal(r.headers.get('x-request-id'), 'req-h1');
    assert.match(r.body.messageId, /^msg-/);
    const o = await waitFor(async () => {
      const g = await get('/orders/ord-h1');
      return g.status === 200 && g.body.applied?.status === 'CREATED' && g.body;
    }, 'ord-h1 applied');
    assert.equal(o.held, null);
    assert.ok(lines.some((l) => l.requestId === 'req-h1' && l.msg === 'request' && l.route === 'orders_post' && l.status === 202));
  });

  it('rejects a body without a usable key (400) but lets bad schema through to the consumer', async () => {
    assert.equal((await post('/orders', { type: 'OrderCreated' })).status, 400);
    assert.equal((await post('/orders', 'not json')).status, 400);
    assert.equal((await post('/orders', [1, 2])).status, 400);
    assert.equal((await post('/orders', { orderId: 'ord-h2', anything: true })).status, 202);
    await waitFor(async () => (await get('/dlq?key=ord-h2')).body.total === 1, 'ord-h2 in the DLQ');
  });

  it('poison: GET /dlq, /dlq/summary and /dlq/{id} show the envelope and what is parked behind it', async () => {
    await post('/orders', created('ord-h3', { items: [{ sku: 'sku-1', qty: 3 }] }), { 'x-request-id': 'req-h3' });
    await post('/orders', { orderId: 'ord-h3', type: 'OrderPaid', seq: 2, warehouse: 'w-1' });
    await waitFor(async () => (await get('/orders/ord-h3')).body.held?.parked === 1, 'ord-h3 seq 2 parked');
    const list = await get('/dlq?errorClass=SchemaError&key=ord-h3');
    assert.equal(list.status, 200);
    assert.equal(list.body.total, 1);
    const e = list.body.entries[0];
    assert.equal(e.headers['x-request-id'], 'req-h3');
    assert.equal(e.parkedBehind, 1);
    assert.ok(Math.abs(e.firstFailureAt - Date.now()) < 60_000, 'the times in the envelope are dates (ms since the epoch), like ts in the log lines');
    assert.equal(e.error.kind, 'poison');
    const one = await get(`/dlq/${e.dlqId}`);
    assert.equal(one.body.payload.items[0].qty, 3);
    const s = await get('/dlq/summary');
    assert.ok(s.body.groups.some((g) => g.class === 'SchemaError' && g.count >= 1));
    assert.ok(lines.some((l) => l.requestId === 'req-h3' && l.msg === 'dead-lettered' && l.dlqId === e.dlqId));
  });

  it('checks filters and ids', async () => {
    assert.equal((await get('/dlq?kind=semantic')).status, 400);
    assert.equal((await get('/dlq?stackHash=xyz')).status, 400);
    assert.equal((await get('/dlq?limit=0')).status, 400);
    assert.equal((await get('/dlq?status=weird')).status, 400);
    assert.equal((await get('/dlq/123')).status, 400);
    assert.equal((await get('/dlq/dlq-999999')).status, 404);
    assert.equal((await get('/orders/nope')).status, 400);
    assert.equal((await get('/orders/ord-unknown')).status, 404);
    assert.equal((await get('/nothing')).status, 404);
    assert.equal((await post('/health', {})).status, 405);
  });

  it('a target that is not a URL gets a 400, and the server goes on', async () => {
    const { hostname, port } = new URL(app.url);
    const status = await new Promise((resolve, reject) => {
      http.get({ hostname, port, path: '//', signal: AbortSignal.timeout(5_000) }, (res) => {
        res.resume();
        res.on('end', () => resolve(res.statusCode));
      }).on('error', reject);
    });
    assert.equal(status, 400);
    assert.equal((await get('/health')).status, 200);
  });

  it('admin routes need the token; a redrive must name a known fix and a bounded rate', async () => {
    assert.equal((await post('/admin/redrive', {})).status, 401);
    assert.equal((await post('/admin/redrive', { fix: 'eval' }, { 'x-admin-token': TOKEN })).status, 400);
    assert.equal((await post('/admin/redrive', { ratePerSec: 1e9 }, { 'x-admin-token': TOKEN })).status, 400);
    assert.equal((await post('/admin/redrive', { workers: 99 }, { 'x-admin-token': TOKEN })).status, 400);
    assert.equal((await post('/admin/redrive', { filter: { kind: 'semantic' } }, { 'x-admin-token': TOKEN })).status, 400);
    assert.equal((await post('/admin/redrive', { ratePerSec: 0.5 }, { 'x-admin-token': TOKEN })).status, 400);
    assert.equal((await post('/admin/nothing', {}, { 'x-admin-token': TOKEN })).status, 404);
  });

  it('a mistyped redrive is refused: it must not turn into a wider or a real one', async () => {
    const jobs = app.pipeline.jobs.size;
    for (const body of [
      { filter: { class: 'SchemaError' } }, // the summary calls it class, the filter errorClass
      { filter: { errorClass: null } },
      { filter: 'SchemaError' },
      { filter: ['SchemaError'] },
      { dryRun: 'true' },
      { dryrun: true },
      { fix: { toString: 1 } },
    ]) assert.equal((await post('/admin/redrive', body, { 'x-admin-token': TOKEN })).status, 400, JSON.stringify(body));
    assert.equal(app.pipeline.jobs.size, jobs, 'no job started');
  });

  it('dry run, then fix-and-replay: the parked event follows and the DLQ entry closes', async () => {
    const dry = await post('/admin/redrive', { filter: { key: 'ord-h3' }, fix: 'rename-qty-to-quantity', dryRun: true }, { 'x-admin-token': TOKEN });
    assert.equal(dry.status, 202);
    const dryDone = await waitFor(async () => {
      const g = await get(`/admin/redrive/${dry.body.id}`, { 'x-admin-token': TOKEN });
      return g.body.state === 'done' && g.body;
    }, 'dry run done');
    assert.equal(dryDone.wouldReplay, 1);
    const r = await post('/admin/redrive', { filter: { key: 'ord-h3' }, fix: 'rename-qty-to-quantity', ratePerSec: 10 }, { 'x-admin-token': TOKEN, 'x-request-id': 'req-redrive' });
    assert.equal(r.status, 202);
    assert.equal(r.headers.get('location'), `/admin/redrive/${r.body.id}`);
    const o = await waitFor(async () => {
      const g = await get('/orders/ord-h3');
      return g.body.applied?.status === 'PAID' && g.body;
    }, 'ord-h3 replayed and its parked event applied');
    assert.equal(o.held, null);
    assert.deepEqual(o.dlq, []);
    const job = await get(`/admin/redrive/${r.body.id}`, { 'x-admin-token': TOKEN });
    assert.equal(job.body.outcomes.succeeded, 1);
    assert.ok(lines.some((l) => l.requestId === 'req-h3' && l.msg === 'succeeded' && l.where === 'redrive'), 'the replay logs the original request id');
    assert.equal((await get('/admin/redrive/job-999999', { 'x-admin-token': TOKEN })).status, 404);
  });

  it('a transient outage: the tiers carry the event, the parking lot keeps order', async () => {
    await post('/admin/downstream', { warehouse: 'w-6', down: true }, { 'x-admin-token': TOKEN });
    await post('/orders', created('ord-h4', { warehouse: 'w-6' }));
    await post('/orders', { orderId: 'ord-h4', type: 'OrderPaid', seq: 2, warehouse: 'w-6' });
    await waitFor(async () => (await get('/orders/ord-h4')).body.held?.state === 'retrying', 'ord-h4 retrying');
    await post('/admin/downstream', { warehouse: 'w-6', down: false }, { 'x-admin-token': TOKEN });
    const o = await waitFor(async () => {
      const g = await get('/orders/ord-h4');
      return g.body.applied?.status === 'PAID' && g.body;
    }, 'ord-h4 applied after the outage', 15_000);
    assert.equal(o.applied.lastSeq, 2);
    assert.equal(app.pipeline.downstream.stats.outOfOrder, 0);
  });

  it('discard drops an entry and releases what waits behind it', async () => {
    await post('/orders', created('ord-h5', { items: [] }));
    await post('/orders', { orderId: 'ord-h5', type: 'OrderPaid', seq: 2, warehouse: 'w-1' });
    const e = await waitFor(async () => (await get('/dlq?key=ord-h5')).body.entries[0], 'ord-h5 dead-lettered');
    await waitFor(async () => (await get('/orders/ord-h5')).body.held?.parked === 1, 'ord-h5 seq 2 parked');
    const d = await post(`/admin/dlq/${e.dlqId}/discard`, {}, { 'x-admin-token': TOKEN });
    assert.equal(d.status, 200);
    assert.equal(d.body.status, 'discarded');
    await waitFor(async () => (await get('/orders/ord-h5')).body.applied?.lastSeq === 2, 'seq 2 released');
    assert.equal((await post(`/admin/dlq/${e.dlqId}/discard`, {}, { 'x-admin-token': TOKEN })).status, 404);
  });

  it('pause and resume the consumers', async () => {
    const p = await post('/admin/consumers/pause', {}, { 'x-admin-token': TOKEN });
    assert.equal(p.body.paused, true);
    await post('/orders', created('ord-h6'));
    await sleep(50);
    assert.equal((await get('/orders/ord-h6')).status, 404, 'nothing consumed while paused');
    assert.equal((await post('/admin/consumers/resume', {}, { 'x-admin-token': TOKEN })).body.paused, false);
    await waitFor(async () => (await get('/orders/ord-h6')).status === 200, 'ord-h6 after resume');
  });

  it('GET /metrics is Prometheus text and agrees with the API', async () => {
    const r = await get('/metrics');
    assert.match(r.headers.get('content-type'), /^text\/plain; version=0.0.4/);
    const text = r.body;
    assert.match(text, /# TYPE dlq_depth gauge/);
    assert.match(text, /# TYPE message_end_to_end_seconds histogram/);
    const depth = (await get('/dlq/summary')).body.depth;
    assert.equal(metricSum(text, 'dlq_depth'), depth);
    assert.ok(metricSum(text, 'dlq_dead_lettered_total', { kind: 'poison', error_class: 'SchemaError' }) >= 3);
    assert.ok(metricSum(text, 'redrive_replayed_total') >= 1);
    assert.ok(metricSum(text, 'http_requests_total', { route: 'orders_post', status: '202' }) >= 8);
    assert.ok(metricSum(text, 'retries_scheduled_total', { tier: '5s' }) >= 1);
  });
});

describe('a server of its own', () => {
  it('expires entries past the retention by itself', async () => {
    const own = await startServer({ port: 0, expireEveryMs: 10, pipelineOptions: { dlq: { maxAgeMs: 1 } } });
    try {
      const { entries } = own.pipeline.dlq;
      own.pipeline.publish({ orderId: 'ord-old', type: 'OrderCreated', seq: 1, warehouse: 'w-1', items: [] });
      await waitFor(() => entries.get('dlq-000001')?.status === 'expired', 'the entry to expire');
      assert.equal(metricSum(await (await fetch(`${own.url}/metrics`)).text(), 'dlq_expired_total'), 1);
    } finally {
      await own.close();
    }
  });

  it('a server without an admin token keeps its admin routes shut, also for a request without the header', async () => {
    for (const adminToken of ['', null]) {
      const own = await startServer({ port: 0, adminToken });
      try {
        for (const headers of [{}, { 'x-admin-token': '' }, { 'x-admin-token': 'null' }]) {
          assert.equal((await fetch(`${own.url}/admin/consumers/pause`, { method: 'POST', headers })).status, 401, `${JSON.stringify(adminToken)} ${JSON.stringify(headers)}`);
        }
      } finally {
        await own.close();
      }
    }
  });

  it('an empty ADMIN_TOKEN is the same as none: it never opens the admin routes to an empty header', async () => {
    const child = spawn(process.execPath, [fileURLToPath(new URL('../../src/index.js', import.meta.url))], { env: { ...process.env, PORT: '0', HOST: '127.0.0.1', ADMIN_TOKEN: '' }, stdio: ['ignore', 'pipe', 'inherit'] });
    try {
      const [line] = await once(createInterface({ input: child.stdout }), 'line');
      const { url } = JSON.parse(line);
      const pause = (token) => fetch(`${url}/admin/consumers/pause`, { method: 'POST', headers: { 'x-admin-token': token } });
      assert.equal((await pause('')).status, 401);
      assert.equal((await pause(TOKEN)).status, 200);
    } finally {
      const exited = once(child, 'exit');
      child.kill('SIGTERM');
      await exited;
    }
  });
});

it('the server keeps an idle connection longer than a balancer does, so it never closes one under a request', async () => {
  const own = await startServer({ port: 0 });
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
