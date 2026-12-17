/**
 * Integration tests over real HTTP: edge PoP, shield and origin on
 * 127.0.0.1 port 0 (startStack). Health, metrics, the X-Cache chain,
 * Vary, private answers per user, purge through the admin API, stale on
 * an origin outage, signed URLs, geo redirect, A/B, request ids.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { after, before, describe, it } from 'node:test';
import { gunzipSync } from 'node:zlib';
import http from 'node:http';
import { abBucket } from '../../src/edge-compute.js';
import { createLogger } from '../../src/log.js';
import { startStack } from '../../src/index.js';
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
});
