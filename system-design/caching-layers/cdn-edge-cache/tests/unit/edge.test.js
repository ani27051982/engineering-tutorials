/**
 * Unit tests of one cache node (EdgeCache) on a virtual clock: hits and
 * misses, Vary, ETag revalidation, stale-while-revalidate, stale-if-error,
 * timeouts, request collapsing, hit-for-pass, client 304s, purges, the
 * error backoff, the fallback upstream and the X-Cache chain.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { VirtualScheduler } from '../../src/clock.js';
import { EdgeCache, UpstreamError, etagMatches } from '../../src/edge.js';
import { edgeWorld, get, ok, scripted } from '../helpers.js';

describe('hits, misses and what is stored', () => {
  it('first request misses, the next one hits with an Age', async () => {
    const w = edgeWorld();
    const a = await w.at(0, get('/articles/7'));
    const b = await w.at(4_000, get('/articles/7'));
    assert.equal(a.cache, 'miss');
    assert.equal(b.cache, 'hit');
    assert.equal(b.headers.age, '3');
    assert.equal(b.headers['x-cache'], 'HIT');
    assert.equal(w.origin.stats.requests, 1);
  });

  it('the edge uses s-maxage (10 s), not the browser max-age (5 s)', async () => {
    const w = edgeWorld();
    await w.at(0, get('/articles/7'));
    assert.equal((await w.at(8_000, get('/articles/7'))).cache, 'hit');
  });

  it('private and no-store answers are passed through, never stored', async () => {
    const w = edgeWorld();
    const a = await w.at(0, get('/api/me', { 'x-user': 'ana' }));
    const b = await w.at(10, get('/api/me', { 'x-user': 'bob' }));
    assert.equal(a.cache, 'pass');
    assert.equal(b.cache, 'pass');
    assert.match(String(b.body), /api\/me/);
    assert.equal(w.node.store.size, 0);
    assert.equal(w.origin.stats.requests, 2);
  });

  it('a 404 is cached for its short TTL (negative caching)', async () => {
    const w = edgeWorld();
    await w.at(0, get('/nope'));
    assert.equal((await w.at(10_000, get('/nope'))).cache, 'hit');
    assert.equal((await w.at(31_000, get('/nope'))).cache, 'miss');
  });

  it('Vary: Accept-Encoding keeps one copy per normalised encoding', async () => {
    const w = edgeWorld();
    const gz = await w.at(0, get('/articles/7', { 'accept-encoding': 'gzip, br' }));
    const id = await w.at(10, get('/articles/7', { 'accept-encoding': 'br' }));
    const gz2 = await w.at(20, get('/articles/7', { 'accept-encoding': 'gzip' }));
    assert.equal(gz.cache, 'miss');
    assert.equal(id.cache, 'miss');
    assert.equal(gz2.cache, 'hit');
    assert.ok(gz.body.byteLength < id.body.byteLength);
    assert.equal(w.node.primaries.get('news.example/articles/7').variants.size, 2);
  });

  it('only allowed request headers go upstream, Accept-Encoding normalised, plus the origin secret', async () => {
    const timers = new VirtualScheduler();
    const up = scripted(timers, () => ok('x', { 'cache-control': 'max-age=60' }));
    const node = new EdgeCache({ name: 'e', timers, upstream: up, upstreamHeaders: { 'x-cdn-auth': 's' } });
    await timers.settle(() => node.handle(get('/x', { 'accept-encoding': 'br, gzip;q=0.8', 'x-forwarded-host': 'evil', cookie: 'a=1' })));
    assert.deepEqual(up.calls[0].headers, { 'x-cdn-auth': 's', 'accept-encoding': 'gzip', cookie: 'a=1' });
  });

  it('an object bigger than maxObjectBytes is served but not stored', async () => {
    const w = edgeWorld({ maxBytes: 100_000, maxObjectBytes: 10_000 });
    const r = await w.at(0, get('/images/7.jpg'));
    assert.equal(r.status, 200);
    assert.equal(w.node.store.size, 0);
    assert.equal(w.node.stats.refusedTooBig, 1);
  });
});

describe('revalidation and stale answers', () => {
  it('a stale copy with an ETag is revalidated: 304 keeps the body and refreshes the age', async () => {
    const w = edgeWorld();
    await w.at(0, get('/images/7.jpg'));
    w.node.purgeTag('image-7', { soft: true });
    const r = await w.at(1_000, get('/images/7.jpg'));
    assert.equal(r.cache, 'revalidated');
    assert.equal(r.status, 200);
    assert.ok(r.body.byteLength > 20_000);
    assert.equal(w.origin.stats.notModified, 1);
    assert.equal((await w.at(2_000, get('/images/7.jpg'))).cache, 'hit');
  });

  it('stale-while-revalidate answers at once and refreshes once in the background', async () => {
    const w = edgeWorld({ rttMs: 100 });
    await w.at(0, get('/articles/7'));
    const t = 12_000;
    await w.timers.run(t);
    const answers = await Promise.all([w.node.handle(get('/articles/7')), w.node.handle(get('/articles/7')), w.node.handle(get('/articles/7'))]);
    assert.deepEqual(answers.map((a) => a.cache), ['stale', 'stale', 'stale']);
    assert.equal(w.timers.now(), t, 'no client waited for the origin');
    await w.timers.run();
    assert.equal(w.node.stats.backgroundRefreshes, 1);
    assert.equal(w.origin.stats.requests, 2);
    assert.equal((await w.at(13_000, get('/articles/7'))).cache, 'hit');
  });

  it('stale-if-error serves the copy when the origin answers 503, then backs off', async () => {
    const w = edgeWorld();
    await w.at(0, get('/articles/7'));
    w.origin.down = '503';
    const a = await w.at(20_000, get('/articles/7'));
    assert.equal(a.cache, 'stale');
    assert.equal(a.status, 200);
    const before = w.origin.stats.requests;
    await w.at(20_500, get('/articles/7'));
    assert.equal(w.origin.stats.requests, before, 'within the backoff the dead origin is not asked again');
    await w.at(21_500, get('/articles/7'));
    assert.equal(w.origin.stats.requests, before + 1, 'after the backoff it is tried again');
  });

  it('a timeout counts as an error: 504 without a copy, the stale copy with one', async () => {
    const timers = new VirtualScheduler();
    let slow = false;
    const up = scripted(timers, () => ok('v', { 'cache-control': 's-maxage=1, stale-if-error=60' }));
    const node = new EdgeCache({ name: 'e', timers, upstreamTimeoutMs: 500, upstream: async (r) => {
      if (slow) await timers.sleep(5_000);
      return up(r);
    } });
    slow = true;
    const cold = await timers.settle(() => node.handle(get('/x')));
    assert.equal(cold.status, 504);
    slow = false;
    await timers.settle(() => node.handle(get('/x')));
    await timers.run(timers.now() + 3_000);
    slow = true;
    const warm = await timers.settle(() => node.handle(get('/x')));
    assert.equal(warm.cache, 'stale');
    assert.equal(String(warm.body), 'v');
  });

  it('without a copy, an upstream failure is an error answer, never a throw', async () => {
    const timers = new VirtualScheduler();
    const node = new EdgeCache({ name: 'e', timers, upstream: async () => {
      throw new UpstreamError('refused', 'connect');
    } });
    const r = await timers.settle(() => node.handle(get('/x')));
    assert.equal(r.status, 502);
    assert.equal(r.cache, 'error');
  });
});

describe('request collapsing', () => {
  it('100 concurrent misses for one key make one upstream request', async () => {
    const w = edgeWorld({ rttMs: 50 });
    const all = await w.timers.settle(() => Promise.all(Array.from({ length: 100 }, () => w.node.handle(get('/articles/9')))));
    assert.equal(w.upstreamCalls, 1);
    assert.equal(all.filter((r) => r.cache === 'collapsed').length, 99);
    assert.ok(all.every((r) => r.status === 200));
  });

  it('without collapsing every miss goes upstream', async () => {
    const w = edgeWorld({ rttMs: 50, collapsing: false });
    await w.timers.settle(() => Promise.all(Array.from({ length: 20 }, () => w.node.handle(get('/articles/9')))));
    assert.equal(w.upstreamCalls, 20);
  });

  it('waiters with another Vary variant do not take the leader answer', async () => {
    const w = edgeWorld({ rttMs: 50 });
    const [a, b] = await w.timers.settle(() => Promise.all([
      w.node.handle(get('/articles/9', { 'accept-encoding': 'gzip' })),
      w.node.handle(get('/articles/9', { 'accept-encoding': 'identity' })),
    ]));
    assert.equal(a.headers['content-encoding'], 'gzip');
    assert.equal(b.headers['content-encoding'], undefined);
    assert.equal(w.upstreamCalls, 2);
  });

  it('after a not-storable answer the key passes without waiting (hit-for-pass)', async () => {
    const w = edgeWorld({ rttMs: 50 });
    await w.at(0, get('/api/me', { 'x-user': 'ana' }));
    assert.ok(w.node.passUntil.holds('news.example/api/me', w.timers.now()));
    const r = await w.at(1_000, get('/api/me', { 'x-user': 'bob' }));
    assert.equal(r.cache, 'pass');
  });
});

describe('hit-for-pass for every refused answer', () => {
  it('an answer without a lifetime marks the key too: later requests do not queue behind one fill', async () => {
    const timers = new VirtualScheduler();
    const node = new EdgeCache({ name: 'e', timers, upstream: scripted(timers, () => ok('x'), 100) });
    await timers.settle(() => node.handle(get('/x')));
    const start = timers.now();
    const took = [];
    for (let i = 0; i < 3; i++) node.handle(get('/x')).then(() => took.push(timers.now() - start));
    await timers.run();
    assert.deepEqual(took, [100, 100, 100]);
  });
});

describe('client conditionals, HEAD, X-Cache', () => {
  it('If-None-Match with the current ETag gets a 304 without a body', async () => {
    const w = edgeWorld();
    const a = await w.at(0, get('/images/3.jpg'));
    const b = await w.at(10, get('/images/3.jpg', { 'if-none-match': `W/${a.headers.etag}` }));
    assert.equal(b.status, 304);
    assert.equal(b.body, null);
    assert.equal(w.node.stats.clientNotModified, 1);
    assert.equal(etagMatches('"a", "b"', 'W/"b"'), true);
    assert.equal(etagMatches('"a"', '"b"'), false);
  });

  it('HEAD is answered from the cache without a body', async () => {
    const w = edgeWorld();
    await w.at(0, get('/images/3.jpg'));
    const r = await w.at(10, { ...get('/images/3.jpg'), method: 'HEAD' });
    assert.equal(r.cache, 'hit');
    assert.equal(r.body, null);
    assert.ok(r.contentLength > 20_000, 'with the size a GET would have');
  });

  it('X-Cache and X-Served-By chain across two tiers; the edge strips Surrogate-Key', async () => {
    const timers = new VirtualScheduler();
    const up = scripted(timers, () => ok('v', { 'cache-control': 'max-age=60', 'surrogate-key': 'a b' }));
    const shield = new EdgeCache({ name: 'shield', tier: 'shield', timers, upstream: up });
    const edge = new EdgeCache({ name: 'edge', timers, upstream: (r) => shield.handle(r) });
    const r = await timers.settle(() => edge.handle(get('/x')));
    assert.equal(r.headers['x-cache'], 'MISS, MISS');
    assert.equal(r.headers['x-served-by'], 'shield, edge');
    assert.equal(r.headers['surrogate-key'], undefined);
    assert.deepEqual(edge.store.peek([...edge.store.keys()][0]).tags, ['a', 'b'], 'the edge still indexed the tags');
  });
});

describe('purge', () => {
  it('purge by URL removes every Vary variant, whatever the query noise', async () => {
    const w = edgeWorld();
    await w.at(0, get('/articles/7', { 'accept-encoding': 'gzip' }));
    await w.at(0, get('/articles/7', { 'accept-encoding': 'identity' }));
    assert.equal(w.node.purgeUrl('news.example', '/articles/7?utm_source=x'), 2);
    assert.equal(w.node.store.size, 0);
    assert.equal(w.node.primaries.size, 0);
    assert.equal(w.node.tags.size, 0);
  });

  it('purge by tag removes every object carrying it', async () => {
    const w = edgeWorld();
    for (const id of [1, 2, 3]) await w.at(0, get(`/articles/${id}`));
    await w.at(0, get('/images/1.jpg'));
    assert.equal(w.node.purgeTag('articles'), 3);
    assert.equal(w.node.store.size, 1);
    assert.equal(w.node.purgeAll(), 1);
  });

  it('soft purge marks stale: the next request is served stale and revalidated with a 304', async () => {
    const w = edgeWorld();
    await w.at(0, get('/articles/7'));
    assert.equal(w.node.purgeTag('article-7', { soft: true }), 1);
    const r = await w.at(1_000, get('/articles/7'));
    assert.equal(r.cache, 'stale');
    await w.timers.run();
    assert.equal(w.origin.stats.notModified, 1);
  });
});

describe('fallback', () => {
  it('when the shield refuses connections the edge goes to the origin directly', async () => {
    const timers = new VirtualScheduler();
    const origin = scripted(timers, () => ok('from origin', { 'cache-control': 'max-age=60' }));
    const shield = new EdgeCache({ name: 'shield', tier: 'shield', timers, upstream: origin });
    shield.up = false;
    const edge = new EdgeCache({ name: 'edge', timers, upstream: (r) => shield.handle(r), fallbackUpstream: origin });
    const r = await timers.settle(() => edge.handle(get('/x')));
    assert.equal(r.status, 200);
    assert.equal(String(r.body), 'from origin');
    assert.equal(edge.stats.fallbackUsed, 1);
  });
});
