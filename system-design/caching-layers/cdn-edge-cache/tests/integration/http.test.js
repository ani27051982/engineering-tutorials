/**
 * Integration tests over real HTTP: edge PoP, shield and origin on
 * 127.0.0.1 port 0 (startStack). Health, metrics, the X-Cache chain,
 * Vary, private answers per user, purge through the admin API, stale on
 * an origin outage, signed URLs, geo redirect, A/B, request ids, hostile
 * request lines, and connections given back after a timeout.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { once } from 'node:events';
import { after, before, describe, it } from 'node:test';
import { gunzipSync } from 'node:zlib';
import http from 'node:http';
import net from 'node:net';
import { abBucket } from '../../src/edge-compute.js';
import { createLogger } from '../../src/log.js';
import { EdgeCache } from '../../src/edge.js';
import { httpUpstream, listen, stopServer } from '../../src/http.js';
import { optionsFromEnv, startStack } from '../../src/index.js';
import { metricSum } from '../../scripts/http-load.js';

const TOKEN = 'test-admin-token';

/** A raw GET with node:http, so gzip bodies are seen as sent. */
function raw(base, path, headers = {}, method = 'GET', body = null) {
  return new Promise((resolve, reject) => {
    const req = http.request(new URL(path, base), { method, headers, agent: false }, (res) => {
      const chunks = [];
      res.on('data', (c) => chunks.push(c));
      res.on('end', () => resolve({ status: res.statusCode, headers: res.headers, body: Buffer.concat(chunks) }));
    });
    req.on('error', reject);
    req.end(body);
  });
}

/** Sends a request line exactly as given (a URL object would clean it up). @returns {Promise<number>} the status */
function rawTarget(base, target, host) {
  const { hostname, port } = new URL(base);
  return new Promise((resolve, reject) => {
    let text = '';
    const socket = net.connect(port, hostname, () => socket.write(`GET ${target} HTTP/1.1\r\nHost: ${host ?? `${hostname}:${port}`}\r\nConnection: close\r\n\r\n`));
    socket.on('data', (c) => (text += c));
    socket.on('error', reject);
    socket.on('close', () => resolve(Number(text.split(' ')[1])));
  });
}

describe('the stack over HTTP', () => {
  let stack;
  const logs = [];
  let nowMs = Date.UTC(2026, 0, 1);
  const admin = (name, body) => raw(stack.url, `/_cdn/${name}`, { 'x-admin-token': TOKEN, 'content-type': 'application/json' }, 'POST', JSON.stringify(body));

  before(async () => {
    stack = await startStack({ port: 0, adminToken: TOKEN, clock: { now: () => nowMs }, logger: createLogger({ sink: (l) => logs.push(JSON.parse(l)) }) });
  });
  after(() => stack.close());

  it('GET /health answers ok with the PoP servers and the origin state', async () => {
    const r = await raw(stack.url, '/health');
    const body = JSON.parse(r.body);
    assert.equal(r.status, 200);
    assert.equal(body.status, 'ok');
    assert.equal(body.servers.length, 2);
    assert.equal(body.origin.up, true);
  });

  it('MISS through both tiers, then HIT at the edge; gzip and identity are separate variants', async () => {
    const a = await raw(stack.url, '/articles/7', { 'accept-encoding': 'gzip' });
    const b = await raw(stack.url, '/articles/7?utm_source=news', { 'accept-encoding': 'gzip' });
    const c = await raw(stack.url, '/articles/7', { 'accept-encoding': 'identity' });
    assert.equal(a.headers['x-cache'], 'MISS, MISS');
    assert.equal(b.headers['x-cache'], 'HIT', 'tracking parameters do not split the key');
    assert.equal(a.headers['content-encoding'], 'gzip');
    assert.match(gunzipSync(a.body).toString(), /articles\/7/);
    assert.equal(c.headers['content-encoding'], undefined);
    assert.match(c.body.toString(), /articles\/7/);
    assert.equal(a.headers.vary, 'Accept-Encoding');
    assert.equal(a.headers['surrogate-key'], undefined, 'tags stay inside the CDN');
  });

  it('a client If-None-Match gets a 304 from the edge', async () => {
    const a = await raw(stack.url, '/images/3.jpg');
    const b = await raw(stack.url, '/images/3.jpg', { 'if-none-match': a.headers.etag });
    assert.equal(b.status, 304);
    assert.equal(b.body.length, 0);
  });

  it('HEAD has the Content-Length of the GET answer, at the edge and at the origin', async () => {
    const full = await raw(stack.url, '/images/5.jpg');
    for (const base of [stack.url, stack.originUrl]) {
      const head = await raw(base, '/images/5.jpg', {}, 'HEAD');
      assert.equal(head.headers['content-length'], full.headers['content-length']);
      assert.equal(head.body.length, 0);
    }
  });

  it('a request target that is no URL gets a 400 and the server lives on', async () => {
    assert.equal(await rawTarget(stack.url, '//'), 400);
    assert.equal(await rawTarget(stack.shieldUrl, '//'), 400);
    assert.equal((await raw(stack.url, '/health')).status, 200);
  });

  it('a Host header with a path in it gets a 400 and cannot poison another page', async () => {
    const { host } = new URL(stack.url);
    assert.equal(await rawTarget(stack.url, '/21', `${host}/articles`), 400);
    assert.equal((await raw(stack.url, '/articles/21')).status, 200);
  });

  it('a body far over the limit gets a 413, and the connection still works', async () => {
    const agent = new http.Agent({ keepAlive: true, maxSockets: 1 });
    const send = async (method, path, body) => {
      const req = http.request(stack.url + path, { method, agent, signal: AbortSignal.timeout(30_000) }).end(body);
      const [res] = await once(req, 'response');
      res.resume();
      await once(res, 'end');
      return [res.statusCode, req.reusedSocket];
    };
    try {
      assert.deepEqual(await send('POST', '/orders', 'x'.repeat(2_000_000)), [413, false]);
      assert.deepEqual(await send('GET', '/health'), [200, true]);
    } finally {
      agent.destroy();
    }
  });

  it('a client that goes away in the middle of its body is not an error of the server', async () => {
    const { hostname, port } = new URL(stack.url);
    const socket = net.connect(port, hostname);
    // The server says "100 Continue" right before it starts to read, so nothing here has to guess when.
    socket.write('POST /broken-off HTTP/1.1\r\nHost: x\r\nContent-Length: 100\r\nExpect: 100-continue\r\n\r\nabc');
    await once(socket, 'data');
    socket.destroy();
    let line;
    while (!(line = logs.find((l) => l.path === '/broken-off'))) await new Promise(setImmediate);
    assert.equal(line.status, 400);
  });

  it('/api/me is private: each user gets their own answer, nothing is stored', async () => {
    for (const user of ['ana', 'bob', 'ana']) {
      const r = await raw(stack.url, '/api/me', { 'x-user': user });
      assert.equal(r.status, 200);
      assert.equal(JSON.parse(r.body).user, user);
      assert.match(r.headers['x-cache'], /PASS$/);
    }
  });

  it('purge by tag through the admin API: the next request misses and sees the new version', async () => {
    const first = await raw(stack.url, '/articles/9');
    const v = await admin('origin', { bump: '/articles/9' });
    assert.equal(JSON.parse(v.body).version, Number(first.headers['x-version']) + 1);
    assert.equal((await raw(stack.url, '/articles/9')).headers['x-version'], first.headers['x-version'], 'cached: the old version until the purge');
    const p = await admin('purge', { tag: 'article-9' });
    assert.ok(JSON.parse(p.body).removed >= 2, 'edge and shield copies');
    const after = await raw(stack.url, '/articles/9');
    assert.equal(after.headers['x-version'], String(JSON.parse(v.body).version));
    assert.equal(after.headers['x-cache'], 'MISS, MISS');
  });

  it('the admin API needs the token', async () => {
    const r = await raw(stack.url, '/_cdn/purge', { 'content-type': 'application/json' }, 'POST', '{"tag":"x"}');
    assert.equal(r.status, 401);
    const bad = await raw(stack.url, '/_cdn/purge', { 'x-admin-token': TOKEN }, 'POST', 'not json');
    assert.equal(bad.status, 400);
  });

  it('the admin API refuses a body that is no object, unknown names and a ttl that is no whole number', async () => {
    for (const body of ['null', '5', '{}']) assert.equal((await raw(stack.url, '/_cdn/purge', { 'x-admin-token': TOKEN }, 'POST', body)).status, 400, body);
    assert.equal((await raw(stack.url, '/_cdn/constructor', { 'x-admin-token': TOKEN })).status, 404);
    for (const ttl of ['0', '1.5', '86401', 'x']) assert.equal((await raw(stack.url, `/_cdn/sign?path=/private/report-7.pdf&ttl=${ttl}`, { 'x-admin-token': TOKEN })).status, 400, ttl);
  });

  it('origin down: a soft-purged article is still served (stale), a never-seen one is an error', async () => {
    await raw(stack.url, '/articles/11');
    await admin('purge', { tag: 'article-11', soft: true });
    await admin('origin', { down: '503' });
    try {
      const r = await raw(stack.url, '/articles/11');
      assert.equal(r.status, 200);
      assert.match(r.headers['x-cache'], /STALE/);
      const cold = await raw(stack.url, '/articles/12');
      assert.equal(cold.status, 503);
    } finally {
      await admin('origin', { down: false });
    }
  });

  it('signed URLs: a fresh link works and is cached once, an expired one gets 403', async () => {
    const s1 = JSON.parse((await raw(stack.url, '/_cdn/sign?path=/private/report-7.pdf&ttl=60', { 'x-admin-token': TOKEN })).body).url;
    const s2 = JSON.parse((await raw(stack.url, '/_cdn/sign?path=/private/report-7.pdf&ttl=120', { 'x-admin-token': TOKEN })).body).url;
    assert.equal((await raw(stack.url, s1)).status, 200);
    assert.equal((await raw(stack.url, s2)).headers['x-cache'], 'HIT');
    nowMs += 90_000;
    const expired = await raw(stack.url, s1);
    assert.equal(expired.status, 403);
    assert.match(expired.body.toString(), /expired/);
    assert.equal((await raw(stack.url, '/private/report-7.pdf')).status, 403);
  });

  it('edge functions: geo redirect on /, sticky A/B on /landing', async () => {
    const r = await raw(stack.url, '/', { 'x-client-country': 'FR' });
    assert.equal(r.status, 302);
    assert.equal(r.headers.location, '/fr/');
    for (const user of ['u1', 'u2', 'u3', 'u4']) {
      const l = await raw(stack.url, '/landing', { cookie: `uid=${user}`, 'x-variant': 'B' });
      const want = abBucket(user) < 50 ? 'B' : 'A';
      assert.equal(l.headers['x-variant'], want);
      assert.match(l.body.toString(), new RegExp(`variant ${want}`));
    }
  });

  it('the request id is echoed, passed upstream and logged by every tier; a bad one is replaced', async () => {
    const r = await raw(stack.url, '/images/4.jpg', { 'x-request-id': 'req-abc-1' });
    assert.equal(r.headers['x-request-id'], 'req-abc-1');
    const lines = logs.filter((l) => l.requestId === 'req-abc-1');
    assert.ok(lines.every((l) => l.msg === 'request' && l.path === '/images/4.jpg'));
    assert.deepEqual(lines.map((l) => l.tier).sort(), ['edge', 'shield'], 'the same id is logged by both tiers on a miss');
    const bad = await raw(stack.url, '/images/4.jpg', { 'x-request-id': 'x y' });
    assert.notEqual(bad.headers['x-request-id'], 'x y');
  });

  it('GET /metrics is Prometheus text and the tiers add up', async () => {
    const r = await raw(stack.url, '/metrics');
    assert.match(r.headers['content-type'], /text\/plain; version=0.0.4/);
    const text = r.body.toString();
    for (const name of ['cdn_requests_total', 'cdn_stale_served_total', 'cdn_upstream_requests_total', 'origin_requests_total', 'cdn_request_duration_seconds_bucket', 'http_requests_total']) {
      assert.match(text, new RegExp(`^${name}`, 'm'));
    }
    const edgeSent = metricSum(text, 'cdn_upstream_requests_total', { tier: 'edge', outcome: 'sent' });
    const shieldRequests = metricSum(text, 'cdn_requests_total', { tier: 'shield' });
    assert.equal(edgeSent, shieldRequests);
    assert.ok(metricSum(text, 'cdn_requests_total', { tier: 'edge', result: 'hit' }) > 0);
    assert.ok(metricSum(text, 'cdn_stale_served_total', { tier: 'edge' }) > 0);
    assert.ok(metricSum(text, 'http_requests_total', { route: 'admin', status: '401' }) >= 1);
  });

  it('http_requests_total tells the tiers apart: a miss is one request at each', async () => {
    const count = async (tier) => metricSum((await raw(stack.url, '/metrics')).body.toString(), 'http_requests_total', { tier, route: 'content' });
    const before = [await count('edge'), await count('shield')];
    await raw(stack.url, '/images/77.jpg');
    await raw(stack.url, '/images/77.jpg');
    assert.deepEqual([await count('edge'), await count('shield')], [before[0] + 2, before[1] + 1]);
  });
});

describe('what must not be reachable or guessable', () => {
  it('only the edge listens on HOST; the shield, which checks no signature, stays on loopback', async () => {
    const stack = await startStack({ host: '0.0.0.0' });
    try {
      assert.equal(new URL(stack.url).hostname, '0.0.0.0');
      assert.deepEqual([stack.shieldUrl, stack.originUrl].map((u) => new URL(u).hostname), ['127.0.0.1', '127.0.0.1']);
    } finally {
      await stack.close();
    }
  });

  it('secrets come from the environment, an empty one counts as not set, and no admin token means no admin API', async () => {
    const set = optionsFromEnv({ PORT: '0', HOST: '127.0.0.1', CDN_ADMIN_TOKEN: 'a', CDN_SIGNING_SECRET: 'b', CDN_ORIGIN_AUTH: 'c' });
    assert.deepEqual(set, { port: 0, host: '127.0.0.1', adminToken: 'a', signingSecret: 'b', originAuth: 'c' });
    const none = { port: 18111, host: undefined, adminToken: undefined, signingSecret: undefined, originAuth: undefined };
    assert.deepEqual(optionsFromEnv({}), none);
    assert.deepEqual(optionsFromEnv({ PORT: '', HOST: '', CDN_ADMIN_TOKEN: '', CDN_SIGNING_SECRET: '', CDN_ORIGIN_AUTH: '' }), none);
    const stack = await startStack({ adminToken: '' });
    try {
      assert.equal((await raw(stack.url, '/_cdn/origin')).status, 401);
    } finally {
      await stack.close();
    }
  });
});

it('requests that timed out give their connections back: a healed upstream is reached again', { timeout: 60_000 }, async () => {
  let hang = true;
  let seen = 0;
  let arrived;
  const server = http.createServer((_req, res) => {
    seen++;
    arrived?.();
    if (!hang) res.setHeader('cache-control', 'max-age=60').end('ok');
  });
  const upstream = httpUpstream(await listen(server), { maxSockets: 2 });
  // Timeouts that fire when the test says so.
  const timeouts = new Set();
  const timers = { now: () => 0, setTimeout: (fn) => (timeouts.add(fn), fn), clearTimeout: (fn) => timeouts.delete(fn) };
  const node = new EdgeCache({ name: 'e', timers, upstream });
  const ask = (url) => node.handle({ method: 'GET', host: 'h', url, headers: {} });
  try {
    const bothArrived = new Promise((resolve) => (arrived = () => seen === 2 && resolve()));
    const stuck = Array.from({ length: 5 }, (_, i) => ask(`/${i}`)); // two on the wire, three waiting for a connection
    await bothArrived;
    for (const fire of timeouts) fire();
    assert.deepEqual((await Promise.all(stuck)).map((r) => r.status), [504, 504, 504, 504, 504]);
    hang = false;
    assert.equal((await ask('/healthy')).status, 200);
  } finally {
    upstream.close();
    await stopServer(server);
  }
});

it('the server keeps an idle connection longer than a balancer does, so it never closes one under a request', async () => {
  const own = await startStack({ port: 0 });
  try {
    for (const url of [`${own.url}/_cdn/health`, `${own.shieldUrl}/_cdn/health`, `${own.originUrl}/health`]) {
      const res = await fetch(url);
      await res.arrayBuffer();
      assert.equal(res.headers.get('keep-alive'), 'timeout=65', 'a balancer usually keeps its connections for 60 s');
    }
  } finally {
    await own.close();
  }
});
