/**
 * The HTTP service on a real server (127.0.0.1, port 0, real timers).
 * Requests are sequential, so the round-robin order is known; nothing
 * asserts on wall-clock speed.
 *
 * Author: Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import http from 'node:http';
import { after, describe, it } from 'node:test';
import { startServer } from '../../src/index.js';
import { metricSum } from '../../scripts/http-load.js';

const TOKEN = 'dev-admin-token';
const apps = [];
after(async () => {
  for (const a of apps) await a.close();
});

async function start(o = {}) {
  const lines = [];
  const app = await startServer({ port: 0, paymentMs: 1, instancePreStopMs: 50, hcIntervalMs: 20, logSink: (l) => lines.push(JSON.parse(l)), ...o });
  apps.push(app);
  const req = async (method, path, { body, session, headers = {} } = {}) => {
    const h = { ...headers };
    if (body !== undefined) h['content-type'] = 'application/json';
    if (session) h.authorization = `Bearer ${session}`;
    const res = await fetch(app.url + path, { method, headers: h, body: body === undefined ? undefined : typeof body === 'string' ? body : JSON.stringify(body) });
    const type = res.headers.get('content-type') ?? '';
    return { status: res.status, body: type.includes('json') ? await res.json() : await res.text(), headers: res.headers };
  };
  const login = async (user = 'ann') => (await req('POST', '/login', { body: { user } })).body.session;
  return { app, req, login, lines };
}

describe('stateless service', () => {
  it('health, readiness and the round trip of a shopper, on four instances', async () => {
    const { req, login } = await start();
    assert.equal((await req('GET', '/health')).body.status, 'ok');
    assert.equal((await req('GET', '/ready')).status, 200);
    const s = await login();
    const seen = new Set();
    for (const sku of ['sku-1', 'sku-2', 'sku-3', 'sku-4']) {
      const r = await req('POST', '/cart/items', { body: { sku }, session: s });
      assert.equal(r.status, 200);
      seen.add(r.headers.get('x-instance'));
    }
    assert.equal(seen.size, 4, 'round robin: four different instances served the four adds');
    assert.deepEqual((await req('GET', '/cart', { session: s })).body.items, ['sku-1', 'sku-2', 'sku-3', 'sku-4']);
    assert.deepEqual((await req('POST', '/checkout', { session: s })).body.ordered.length, 4);
  });

  it('the session cookie works as well as a bearer token', async () => {
    const { app } = await start();
    const res = await fetch(`${app.url}/login`, { method: 'POST', headers: { 'content-type': 'application/json' }, body: '{"user":"cookie"}' });
    const cookie = res.headers.get('set-cookie');
    assert.match(cookie, /^session=[A-Za-z0-9_-]{22}; Path=\/; HttpOnly; SameSite=Lax/);
    const who = await fetch(`${app.url}/whoami`, { headers: { cookie: cookie.split(';')[0] } });
    assert.equal((await who.json()).user, 'cookie');
  });

  it('read-your-writes: a lagging replica hides the item unless X-Cart-Version is sent', async () => {
    const { req, login } = await start({ replicaLagMs: 60_000 });
    const s = await login();
    const add = await req('POST', '/cart/items', { body: { sku: 'sku-9' }, session: s });
    const cv = add.headers.get('x-cart-version');
    assert.ok(Number(cv) > 0);
    const stale = await req('GET', '/cart', { session: s });
    assert.deepEqual(stale.body.items, []);
    assert.equal(stale.body.from, 'replica');
    const fresh = await req('GET', '/cart', { session: s, headers: { 'x-cart-version': cv } });
    assert.deepEqual(fresh.body.items, ['sku-9']);
    assert.equal(fresh.body.from, 'primary');
  });

  it('uploads are readable from every instance; cron runs once per tick', async () => {
    const { req, login } = await start();
    const s = await login();
    const up = await req('POST', '/uploads', { body: { name: 'a.txt', content: 'hi' }, session: s });
    for (let i = 0; i < 4; i++) assert.equal((await req('GET', `/uploads/${up.body.id}`, { session: s })).status, 200);
    const c = await req('POST', '/admin/cron', { body: { tick: 7 }, headers: { 'x-admin-token': TOKEN } });
    assert.equal(c.body.runs, 1);
  });

  it('a price change is seen by every instance at once (cache invalidation)', async () => {
    const { req } = await start();
    for (let i = 0; i < 4; i++) await req('GET', '/products/sku-5');
    assert.equal((await req('PUT', '/products/sku-5', { body: { price: 4999 }, headers: { 'x-admin-token': TOKEN } })).status, 200);
    for (let i = 0; i < 4; i++) assert.equal((await req('GET', '/products/sku-5')).body.price, 4999);
  });

  it('scale out and in: new instances serve at once, drained ones leave without errors', async () => {
    const { req, login } = await start();
    const s = await login();
    const out = await req('POST', '/admin/scale', { body: { instances: 6 }, headers: { 'x-admin-token': TOKEN } });
    assert.deepEqual(out.body.booted, ['i-5', 'i-6']);
    const inn = await req('POST', '/admin/scale', { body: { instances: 1 }, headers: { 'x-admin-token': TOKEN } });
    assert.equal(inn.body.drained.length, 5);
    assert.equal((await req('GET', '/whoami', { session: s })).status, 200, 'the session outlived the instance that created it');
    const list = await req('GET', '/admin/instances', { headers: { 'x-admin-token': TOKEN } });
    assert.equal(list.body.instances.length, 1);
    const m = (await req('GET', '/metrics')).body;
    assert.equal(metricSum(m, 'instance_requests_total'), 2, 'the requests of drained instances still count');
    assert.equal(metricSum(m, 'instances_drained_total'), 5);
    assert.equal(metricSum(m, 'lb_refused_total'), 0);
  });

  it('rate limit: 429 after 20 requests in 10 s from one client', async () => {
    const { req } = await start();
    const codes = [];
    for (let i = 0; i < 22; i++) codes.push((await req('GET', '/products/sku-1')).status);
    assert.deepEqual(codes.slice(-2), [429, 429]);
    assert.equal(codes.filter((c) => c === 200).length, 20);
  });

  it('bad requests: 400 on bad JSON, 404 on unknown routes, 403 on admin without a token, 401 without a session', async () => {
    const { req } = await start();
    assert.equal((await req('POST', '/login', { body: 'not json' })).status, 400);
    assert.equal((await req('POST', '/login', { body: '[1]' })).status, 400);
    assert.equal((await req('GET', '/nope')).status, 404);
    assert.equal((await req('POST', '/admin/scale', { body: { instances: 2 } })).status, 403);
    assert.equal((await req('POST', '/admin/scale', { body: { instances: 99 }, headers: { 'x-admin-token': TOKEN } })).status, 400);
    assert.equal((await req('GET', '/cart')).status, 401);
  });

  it('bug_malformed_request_target_kills_the_process: `GET //` is a 400', async () => {
    const { app, req } = await start();
    const raw = (target) => new Promise((resolve, reject) => {
      const r = http.request({ host: '127.0.0.1', port: new URL(app.url).port, path: target }, (res) => {
        let text = '';
        res.on('data', (d) => { text += d; });
        res.on('end', () => resolve({ status: res.statusCode, body: JSON.parse(text) }));
      });
      r.on('error', reject);
      r.end();
    });
    for (const target of ['//', '///', 'http://[']) assert.deepEqual(await raw(target), { status: 400, body: { error: 'bad request target' } });
    assert.equal((await req('GET', '/health')).status, 200);
  });

  it('bug_checkout_cut_by_a_stopped_instance_loses_the_cart', async () => {
    const { app, login } = await start({ instances: 2, paymentMs: 20 });
    const { gateway } = app;
    const session = await login(); // i-1
    const ask = (method, path, body) => gateway.forward({ method, path, body, session, ip: '198.51.100.9' });
    assert.equal((await ask('POST', '/cart/items', { sku: 'sku-1' })).status, 200); // i-2
    const paying = ask('POST', '/checkout'); // i-1, now waiting for the payment
    gateway.members[0].inst.stop();
    assert.equal((await paying).status, 502);
    const again = await ask('POST', '/checkout'); // i-2
    assert.equal(again.status, 200);
    assert.deepEqual(again.body.ordered, ['sku-1']);
    assert.ok(again.cartVersion > 0);
  });

  it('bug_client_picks_its_own_ip: only the last X-Forwarded-For entry counts', async () => {
    const { req } = await start({ trustForwardedFor: true, config: { windowMs: 3_600_000 } }); // one long window: no edge to cross on a slow machine
    const codes = [];
    for (let i = 0; i < 25; i++) codes.push((await req('GET', '/products/sku-1', { headers: { 'x-forwarded-for': `1.2.3.${i}, 203.0.113.9` } })).status);
    assert.equal(codes.filter((c) => c === 200).length, 20);
    assert.equal((await req('GET', '/products/sku-1', { headers: { 'x-forwarded-for': '203.0.113.9, 203.0.113.10' } })).status, 200);
  });

  it('bug_empty_admin_token_lets_everyone_in', async () => {
    const { req } = await start({ adminToken: '' });
    assert.equal((await req('GET', '/admin/instances', { headers: { 'x-admin-token': '' } })).status, 403);
    assert.equal((await req('GET', '/admin/instances')).status, 403);
  });

  it('request ids: echoed, logged as one JSON line with the instance that answered', async () => {
    const { req, login, lines } = await start();
    const s = await login();
    const r = await req('GET', '/whoami', { session: s, headers: { 'x-request-id': 'req-42' } });
    assert.equal(r.headers.get('x-request-id'), 'req-42');
    const line = lines.find((l) => l.requestId === 'req-42');
    assert.equal(line.msg, 'request');
    assert.equal(line.route, 'whoami');
    assert.equal(line.status, 200);
    assert.equal(line.instance, r.headers.get('x-instance'));
    const bad = await req('GET', '/health', { headers: { 'x-request-id': 'no spaces allowed' } });
    assert.notEqual(bad.headers.get('x-request-id'), 'no spaces allowed');
  });

  it('GET /metrics exposes the stateless SLIs', async () => {
    const { req, login } = await start();
    const s = await login();
    await req('GET', '/cart', { session: s });
    await req('GET', '/cart', { session: 'nope' });
    const r = await req('GET', '/metrics');
    assert.match(r.headers.get('content-type'), /^text\/plain; version=0.0.4/);
    const m = r.body;
    assert.equal(metricSum(m, 'session_lookups_total', { result: 'hit' }), 1);
    assert.equal(metricSum(m, 'session_lookups_total', { result: 'miss' }), 1);
    assert.equal(metricSum(m, 'instances', { state: 'ready' }), 4);
    assert.equal(metricSum(m, 'instance_config_version'), 4);
    assert.ok(metricSum(m, 'store_round_trips_total') >= 3);
    assert.equal(metricSum(m, 'ready'), 1);
    assert.match(m, /^http_request_duration_seconds_bucket\{route="cart_get",le="\+Inf"\} 2$/m);
  });
});

describe('stateful service (the bugs, on a real server)', () => {
  it('logged out on the next request, cart items on four instances, uploads 404, cron x4', async () => {
    const { req, login } = await start({ mode: 'stateful' });
    const s = await login(); // instance 1
    const codes = [];
    for (let i = 0; i < 4; i++) codes.push((await req('GET', '/whoami', { session: s })).status);
    assert.deepEqual(codes, [401, 401, 401, 200]);
    // With the sessions fixed the next two show: carts and files per instance.
    const half = await start({ mode: 'stateful', options: { sessions: 'store' } });
    const t = await half.login();
    for (const sku of ['sku-1', 'sku-2', 'sku-3', 'sku-4']) assert.equal((await half.req('POST', '/cart/items', { body: { sku }, session: t })).body.items, 1);
    assert.equal((await half.req('POST', '/checkout', { session: t })).body.ordered.length, 1);
    const up = await half.req('POST', '/uploads', { body: { name: 'a.txt', content: 'hi' }, session: t });
    const reads = [];
    for (let i = 0; i < 4; i++) reads.push((await half.req('GET', `/uploads/${up.body.id}`, { session: t })).status);
    assert.deepEqual(reads, [404, 404, 404, 200]);
    const c = await req('POST', '/admin/cron', { body: { tick: 1 }, headers: { 'x-admin-token': TOKEN } });
    assert.equal(c.body.runs, 4);
    const m = (await req('GET', '/metrics')).body;
    assert.equal(metricSum(m, 'session_lookups_total', { result: 'miss' }), 3);
    assert.equal(metricSum(m, 'cron_runs_total'), 4);
  });

  it('config drift: baked config stays old, external config follows the change', async () => {
    for (const [mode, want] of [['stateful', [1, 1, 1, 1]], ['stateless', [2, 2, 2, 2]]]) {
      const { req } = await start({ mode, options: mode === 'stateless' ? { config: 'external-nocache' } : {} });
      await req('PUT', '/admin/config', { body: { rateLimit: 10 }, headers: { 'x-admin-token': TOKEN } });
      for (let i = 0; i < 4; i++) await req('GET', '/products/sku-1');
      const list = await req('GET', '/admin/instances', { headers: { 'x-admin-token': TOKEN } });
      assert.deepEqual(list.body.instances.map((x) => x.configVersion), want, mode);
    }
  });
});

describe('signed tokens', () => {
  it('any instance verifies the token; with no deny list, logout cannot revoke it', async () => {
    const { req, login } = await start({ mode: 'tokens', options: { denyList: 'none' } });
    const t = await login();
    assert.equal(t.split('.').length, 3);
    for (let i = 0; i < 4; i++) assert.equal((await req('GET', '/whoami', { session: t })).status, 200);
    assert.equal((await req('POST', '/logout', { session: t })).body.revoked, false);
    assert.equal((await req('GET', '/whoami', { session: t })).status, 200);
  });

  it('with the deny list pushed by pub/sub, logout revokes on every instance, also on new ones', async () => {
    const { req, login } = await start({ mode: 'tokens' });
    const t = await login();
    assert.equal((await req('POST', '/logout', { session: t })).body.revoked, true);
    assert.equal((await req('POST', '/admin/scale', { body: { instances: 8 }, headers: { 'x-admin-token': TOKEN } })).status, 200);
    for (let i = 0; i < 8; i++) assert.equal((await req('GET', '/whoami', { session: t })).status, 401);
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
