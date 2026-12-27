/**
 * Integration: the real service on a localhost node:http server, with all
 * the pieces wired together (Snowflake IDs -> base62 codes -> cache-aside
 * store -> redirects -> click analytics).
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import http from 'node:http';
import { after, before, describe, it } from 'node:test';
import { ManualClock } from '../../src/clock.js';
import { buildApp } from '../../src/index.js';
import { UrlShortener, createServer } from '../../src/service.js';
import { DEFAULT_EPOCH_MS, SnowflakeGenerator } from '../../src/snowflake.js';
import { CachedStore } from '../../src/store.js';

/** Starts a server on an ephemeral port and returns helpers for it. */
async function startServer(options = {}) {
  const clock = options.clock ?? new ManualClock(DEFAULT_EPOCH_MS + 86_400_000);
  const parts = buildApp({ clock, ...options, baseUrl: 'http://sho.rt' });
  const server = createServer(parts.app);
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  const base = `http://127.0.0.1:${server.address().port}`;
  const post = (body, headers = { 'content-type': 'application/json' }) =>
    fetch(`${base}/shorten`, { method: 'POST', headers, body: typeof body === 'string' ? body : JSON.stringify(body) });
  const get = (path, headers = {}) => fetch(`${base}${path}`, { redirect: 'manual', headers });
  const close = () => new Promise((resolve) => server.close(resolve));
  return { ...parts, clock, base, post, get, close };
}

describe('url shortener over HTTP', () => {
  let s;
  before(async () => {
    s = await startServer({ cacheCapacity: 100 });
  });
  after(() => s.close());

  it('shortens, redirects and reports click stats end to end', async () => {
    const created = await s.post({ url: 'https://example.com/article?id=7' });
    assert.equal(created.status, 201);
    const link = await created.json();
    assert.match(link.code, /^[0-9a-zA-Z]+$/);
    assert.equal(created.headers.get('location'), `http://sho.rt/${link.code}`);

    for (const referer of ['https://news.example/a', 'https://news.example/b', undefined]) {
      const r = await s.get(`/${link.code}`, referer ? { referer } : {});
      assert.equal(r.status, 302);
      assert.equal(r.headers.get('location'), 'https://example.com/article?id=7');
    }

    const stats = await (await s.get(`/stats/${link.code}`)).json();
    assert.equal(stats.url, 'https://example.com/article?id=7');
    assert.equal(stats.clicks.total, 3);
    assert.deepEqual(stats.clicks.topReferrers, [
      { referrer: 'news.example', clicks: 2 },
      { referrer: 'direct', clicks: 1 },
    ]);
  });

  it('serves repeated redirects from the cache, not the database', async () => {
    const { code } = await (await s.post({ url: 'https://example.com/popular' })).json();
    const readsBefore = s.db.reads;
    for (let i = 0; i < 20; i++) await s.get(`/${code}`);
    assert.equal(s.db.reads - readsBefore, 1, 'only the first redirect reads the database');
    const health = await (await s.get('/health')).json();
    assert.equal(health.status, 'ok');
    assert.ok(health.cache.hits >= 19);
  });

  it('uses 301 with a cache header for permanent links', async () => {
    const { code } = await (await s.post({ url: 'https://example.com/forever', permanent: true })).json();
    const r = await s.get(`/${code}`);
    assert.equal(r.status, 301);
    assert.equal(r.headers.get('cache-control'), 'public, max-age=86400');
  });

  it('supports custom aliases and returns 409 when one is taken', async () => {
    assert.equal((await s.post({ url: 'https://example.com/x', alias: 'black-friday' })).status, 201);
    const again = await s.post({ url: 'https://example.com/y', alias: 'black-friday' });
    assert.equal(again.status, 409);
    assert.match((await again.json()).error, /already taken/);
    assert.equal((await s.get('/black-friday')).headers.get('location'), 'https://example.com/x');
  });

  it('maps bad requests to the right status codes', async () => {
    assert.equal((await s.post('{not json')).status, 400);
    assert.equal((await s.post({ url: 'javascript:alert(1)' })).status, 400);
    assert.equal((await s.post('[]')).status, 400);
    assert.equal((await s.post({ url: 'https://e.com' }, { 'content-type': 'text/plain' })).status, 415);
    assert.equal((await s.post(JSON.stringify({ url: 'https://e.com/' + 'a'.repeat(9000) }))).status, 413);
    assert.equal((await s.get('/shorten')).status, 405);
    assert.equal((await fetch(`${s.base}/abcd`, { method: 'DELETE' })).status, 405);
    assert.equal((await s.get('/doesnotexist')).status, 404);
    assert.equal((await s.get('/stats/doesnotexist')).status, 404);
    assert.equal((await s.get('/a/b/c')).status, 404);
    assert.equal((await s.get('/%E0%A4%A')).status, 400);
  });

  it('answers 400 to a target that is no URL, and goes on serving', async () => {
    // fetch() would tidy the path up, so send it raw.
    const status = await new Promise((resolve, reject) => {
      http.get(`${s.base}`, { path: '//', agent: false }, (res) => resolve(res.resume().statusCode)).on('error', reject);
    });
    assert.equal(status, 400);
    assert.equal((await s.get('/health')).status, 200);
  });

  it('creates unique codes under concurrent requests', async () => {
    const responses = await Promise.all(Array.from({ length: 200 }, (_, i) => s.post({ url: `https://example.com/${i}` })));
    const codes = await Promise.all(responses.map(async (r) => (assert.equal(r.status, 201), (await r.json()).code)));
    assert.equal(new Set(codes).size, 200);
  });
});

describe('several instances sharing one database', () => {
  it('never collide because each has its own Snowflake worker id', async () => {
    const clock = new ManualClock(DEFAULT_EPOCH_MS + 1000); // all instances see the same instant
    const a = await startServer({ clock, workerId: 1 });
    // Instance b shares a's database but has its own cache and worker id.
    const bApp = new UrlShortener({
      store: new CachedStore(a.db),
      ids: new SnowflakeGenerator({ workerId: 2, clock }),
      analytics: a.analytics,
      clock,
    });
    const b = createServer(bApp);
    await new Promise((resolve) => b.listen(0, '127.0.0.1', resolve));
    const bBase = `http://127.0.0.1:${b.address().port}`;
    try {
      const make = (base, i) =>
        fetch(`${base}/shorten`, { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify({ url: `https://e.com/${i}` }) });
      const all = await Promise.all(Array.from({ length: 50 }, (_, i) => make(i % 2 ? a.base : bBase, i)));
      assert.ok(all.every((r) => r.status === 201));
      const codes = await Promise.all(all.map(async (r) => (await r.clone().json()).code));
      assert.equal(new Set(codes).size, 50);
      assert.equal(a.app.m.hashRetries.total() + bApp.m.hashRetries.total(), 0, 'no code was ever taken');
      // A link made on one instance redirects from the other.
      const { code } = await all[0].json();
      assert.equal((await fetch(`${a.base}/${code}`, { redirect: 'manual' })).status, 302);
    } finally {
      await a.close();
      await new Promise((resolve) => b.close(resolve));
    }
  });
});
