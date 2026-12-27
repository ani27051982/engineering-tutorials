/**
 * Integration: the scaled service (buildScaledApp, what `make run` starts)
 * on a real node:http server on 127.0.0.1, port 0: metrics, request ids and
 * structured logs, deletion, rate limits, blocked domains, expiry, a failing
 * database and a short concurrent load run.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import net from 'node:net';
import { createInterface } from 'node:readline';
import { fileURLToPath } from 'node:url';
import { after, before, describe, it } from 'node:test';
import { httpLoad } from '../../scripts/http-load.js';
import { ManualClock } from '../../src/clock.js';
import { DEV_CODE_KEY, buildApp, buildScaledApp, serve } from '../../src/index.js';
import { FeistelCodec } from '../../src/keygen.js';
import { createLogger } from '../../src/log.js';
import { createServer } from '../../src/service.js';
import { StoreUnavailableError } from '../../src/store.js';

async function start(options = {}) {
  const clock = new ManualClock(Date.UTC(2026, 4, 1));
  const lines = [];
  const parts = buildScaledApp({
    clock,
    baseUrl: 'http://sho.rt',
    adminToken: 'admin-secret',
    trustProxy: true,
    logger: createLogger({ sink: (l) => lines.push(JSON.parse(l)), clock }),
    limits: { createPerSec: 1, createBurst: 3, redirectPerSec: 1000, redirectBurst: 1000 },
    ...options,
  });
  const server = createServer(parts.app);
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  const base = `http://127.0.0.1:${server.address().port}`;
  let ipSeq = 0;
  const post = (body, headers = {}) =>
    fetch(`${base}/shorten`, { method: 'POST', headers: { 'content-type': 'application/json', 'x-forwarded-for': `198.51.100.${++ipSeq % 250}`, ...headers }, body: JSON.stringify(body) });
  const get = (path, headers = {}) => fetch(`${base}${path}`, { redirect: 'manual', headers });
  const close = () => new Promise((resolve) => server.close(resolve));
  return { ...parts, clock, lines, base, post, get, close };
}

describe('scaled service over HTTP', () => {
  let s;
  before(async () => {
    s = await start();
  });
  after(() => s.close());

  it('serves Prometheus metrics that count what happened', async () => {
    const { code } = await (await s.post({ url: 'https://example.com/m' })).json();
    for (let i = 0; i < 3; i++) assert.equal((await s.get(`/${code}`)).status, 302);
    assert.equal((await s.get('/zzzzzzz')).status, 404);
    s.pump();
    const r = await s.get('/metrics');
    assert.equal(r.headers.get('content-type'), 'text/plain; version=0.0.4; charset=utf-8');
    const text = await r.text();
    const value = (re) => Number(text.match(re)?.[1]);
    assert.ok(value(/^http_requests_total\{route="redirect",status="302"\} (\d+)$/m) >= 3);
    assert.ok(value(/^http_requests_total\{route="redirect",status="404"\} (\d+)$/m) >= 1);
    assert.ok(value(/^http_request_duration_seconds_count\{route="redirect"\} (\d+)$/m) >= 4);
    assert.ok(value(/^cache_lookups_total\{result="hit"\} (\d+)$/m) >= 2);
    assert.ok(value(/^click_events_total\{stage="processed"\} (\d+)$/m) >= 3);
    assert.ok(value(/^links_created_total\{kind="kgs"\} (\d+)$/m) >= 1);
    assert.match(text, /^# TYPE http_request_duration_seconds histogram$/m);
  });

  it('echoes a valid X-Request-Id and logs one JSON line with it', async () => {
    const r = await s.get('/health', { 'x-request-id': 'lb-trace-42' });
    assert.equal(r.headers.get('x-request-id'), 'lb-trace-42');
    const line = s.lines.find((l) => l.requestId === 'lb-trace-42');
    assert.deepEqual({ msg: line.msg, route: line.route, status: line.status, method: line.method }, { msg: 'request', route: 'health', status: 200, method: 'GET' });
    const other = await s.get('/health');
    assert.match(other.headers.get('x-request-id'), /^req-/);
  });

  it('deletes with the admin token only, then answers 410', async () => {
    const { code } = await (await s.post({ url: 'https://example.com/d' })).json();
    const del = (headers) => fetch(`${s.base}/links/${code}`, { method: 'DELETE', headers });
    const denied = await del({});
    assert.equal(denied.status, 401);
    assert.equal(denied.headers.get('www-authenticate'), 'Bearer');
    assert.equal((await del({ authorization: 'Bearer wrong' })).status, 401);
    assert.equal((await del({ authorization: 'Bearer admin-secret' })).status, 204);
    assert.equal((await s.get(`/${code}`)).status, 410);
    assert.equal((await del({ authorization: 'Bearer admin-secret' })).status, 404);
  });

  it('rate limits creates per client IP with 429 and Retry-After', async () => {
    const ip = { 'x-forwarded-for': '203.0.113.7' };
    const statuses = [];
    for (let i = 0; i < 5; i++) statuses.push((await s.post({ url: `https://example.com/rl/${i}` }, ip)).status);
    assert.deepEqual(statuses, [201, 201, 201, 429, 429]);
    const limited = await s.post({ url: 'https://example.com/rl/x' }, ip);
    assert.equal(limited.headers.get('retry-after'), '1');
    assert.equal((await s.post({ url: 'https://example.com/rl/y' }, { 'x-forwarded-for': '203.0.113.8' })).status, 201);
  });

  it('rejects blocked domains with 403 and expired links with 410', async () => {
    assert.equal((await s.post({ url: 'https://cdn.malware.example/x.exe' })).status, 403);
    const { code } = await (await s.post({ url: 'https://example.com/flash', ttlSeconds: 30 })).json();
    assert.equal((await s.get(`/${code}`)).status, 302);
    s.clock.advance(30_000);
    assert.equal((await s.get(`/${code}`)).status, 410);
  });

  it('a client behind the proxy cannot dodge the limit with its own X-Forwarded-For', async () => {
    const statuses = [];
    for (let i = 0; i < 5; i++) {
      // What the server gets when the client sends "10.9.9.<i>" and the proxy appends the real address.
      statuses.push((await s.post({ url: `https://example.com/spoof/${i}` }, { 'x-forwarded-for': `10.9.9.${i}, 203.0.113.50` })).status);
    }
    assert.deepEqual(statuses, [201, 201, 201, 429, 429]);
  });

  it('reserves its own routes as aliases', async () => {
    for (const alias of ['metrics', 'links']) assert.equal((await s.post({ url: 'https://example.com', alias })).status, 400);
  });
});

describe('database failures over HTTP', () => {
  it('answers 503 with Retry-After when the database is down, and recovers', async () => {
    const s = await start({ limits: false });
    try {
      const { code } = await (await s.post({ url: 'https://example.com/f' })).json();
      s.db.hook = () => {
        throw new StoreUnavailableError('all replicas timed out');
      };
      const r = await s.get(`/${code}`);
      assert.equal(r.status, 503);
      assert.equal(r.headers.get('retry-after'), '1');
      s.db.hook = null;
      assert.equal((await s.get(`/${code}`)).status, 302, 'errors are not cached');
      const text = await (await s.get('/metrics')).text();
      assert.match(text, /^redirects_total\{status="503"\} 1$/m);
    } finally {
      await s.close();
    }
  });
});

describe('the server that make run starts', () => {
  const run = async (env, options) => {
    const lines = [];
    const s = serve({ PORT: '0', ...env }, { sink: (l) => lines.push(JSON.parse(l)), ...options });
    await once(s.server, 'listening');
    const base = `http://127.0.0.1:${s.server.address().port}`;
    const shorten = (url, headers = {}) => fetch(`${base}/shorten`, { method: 'POST', headers: { 'content-type': 'application/json', ...headers }, body: JSON.stringify({ url }) });
    return { ...s, base, lines, shorten };
  };

  it('treats empty variables as not set, and warns about the public code key', async () => {
    const s = await run({ CODE_KEY: '', ADMIN_TOKEN: '', TRUST_PROXY: '', INSTANCE_ID: '' });
    try {
      assert.equal(s.lines.filter((l) => l.level === 'warn' && l.msg.includes('CODE_KEY')).length, 1);
      const { code } = await (await s.shorten('https://example.com')).json();
      assert.equal(code, new FeistelCodec({ key: DEV_CODE_KEY }).encode(0));
      assert.equal((await fetch(`${s.base}/links/${code}`, { method: 'DELETE', headers: { authorization: 'Bearer ' } })).status, 403);
      assert.equal(s.app.trustProxy, false, 'without TRUST_PROXY the header is ignored');
    } finally {
      await s.shutdown();
    }
  });

  it('takes CODE_KEY and TRUST_PROXY from the environment', async () => {
    const s = await run({ CODE_KEY: 'k-1', TRUST_PROXY: '1' });
    try {
      assert.equal(s.lines.filter((l) => l.level === 'warn').length, 0);
      const { code } = await (await s.shorten('https://example.com')).json();
      assert.equal(code, new FeistelCodec({ key: 'k-1' }).encode(0));
      for (let i = 0; i < 25; i++) assert.equal((await s.shorten('https://example.com', { 'x-forwarded-for': `198.51.100.${i}` })).status, 201);
    } finally {
      await s.shutdown();
    }
  });

  it('shutdown ships the clicks that are still in memory, and does not wait for ever for a stuck client', async () => {
    const s = await run({ CODE_KEY: 'k-1' }, { graceMs: 20 });
    const { code } = await (await s.shorten('https://example.com')).json();
    for (let i = 0; i < 3; i++) await fetch(`${s.base}/${code}`, { redirect: 'manual' });
    const connected = once(s.server, 'connection');
    const stuck = net.connect(s.server.address().port, '127.0.0.1', () => stuck.write('GET /health HTTP/1.1\r\n')); // never finished
    stuck.on('error', () => {});
    await connected;
    await s.shutdown();
    stuck.destroy();
    assert.equal(s.analytics.summary(code).total, 3);
    assert.equal(s.lines.at(-1).msg, 'stopped');
    assert.equal(s.lines.at(-1).clicksNotSent, 0);
  });

  it('stops cleanly on SIGTERM', async () => {
    const child = spawn(process.execPath, [fileURLToPath(new URL('../../src/index.js', import.meta.url))], { env: { ...process.env, PORT: '0', CODE_KEY: 'k-1' }, stdio: ['ignore', 'pipe', 'inherit'] });
    try {
      const lines = createInterface({ input: child.stdout })[Symbol.asyncIterator]();
      const { value } = await lines.next();
      const { msg, port } = JSON.parse(value);
      assert.equal(msg, 'listening');
      assert.equal((await fetch(`http://127.0.0.1:${port}/health`)).status, 200);
      const exited = once(child, 'exit');
      child.kill('SIGTERM');
      assert.deepEqual(await exited, [0, null]);
      const rest = [];
      for await (const line of lines) rest.push(JSON.parse(line).msg);
      assert.equal(rest.at(-1), 'stopped');
    } finally {
      child.kill('SIGKILL');
    }
  });
});

describe('basic service', () => {
  it('also exposes /metrics, and DELETE is off without an admin token', async () => {
    const parts = buildApp({ baseUrl: 'http://sho.rt' });
    const server = createServer(parts.app);
    await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
    const base = `http://127.0.0.1:${server.address().port}`;
    try {
      const text = await (await fetch(`${base}/metrics`)).text();
      assert.match(text, /cache_lookups_total\{result="hit"\} 0/);
      assert.equal((await fetch(`${base}/links/abcd`, { method: 'DELETE' })).status, 403);
    } finally {
      await new Promise((resolve) => server.close(resolve));
    }
  });
});

describe('short concurrent load run (correctness only)', () => {
  it('serves every redirect correctly and the counts add up', async () => {
    const report = await httpLoad({ clients: 8, links: 40, redirects: 400 });
    assert.deepEqual(report.problems, []);
    assert.equal(report.metricsRedirects, 400);
    assert.equal(report.analyticsClicks, 400);
  });
});
