/**
 * Unit tests for the scaled service (buildScaledApp): custom aliases under
 * concurrency, expiry, deletion, abuse protection, code strategies and the
 * consistency each choice gives across instances.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { ClickAnalytics } from '../../src/analytics.js';
import { ManualClock } from '../../src/clock.js';
import { buildScaledApp } from '../../src/index.js';
import { HashCodes, RangeAllocator } from '../../src/keygen.js';
import { Registry } from '../../src/metrics.js';
import { TieredReadCache } from '../../src/readcache.js';
import { HttpError, UrlShortener } from '../../src/service.js';
import { ShardedStore } from '../../src/sharding.js';

const isHttp = (status) => (err) => err instanceof HttpError && err.status === status;

/** Two app servers sharing one database, allocator and click log. */
function cluster(options = {}) {
  const clock = new ManualClock(Date.UTC(2026, 3, 1));
  const db = new ShardedStore({ shards: 4, followers: 2, replication: 'sync', clock });
  const allocator = new RangeAllocator({ rangeSize: 100 });
  const analytics = new ClickAnalytics({ clock });
  const shared = { clock, db, allocator, analytics, limits: false, baseUrl: 'https://sho.rt', cache: { ttlMs: 60_000, negativeTtlMs: 5_000 }, ...options };
  const a = buildScaledApp({ ...shared, instanceId: 'a' });
  const b = buildScaledApp({ ...shared, instanceId: 'b', broker: a.broker, consumer: a.consumer });
  return { clock, db, a, b };
}

describe('scaled service', () => {
  it('creates 7-character codes from KGS ranges, unique across instances', async () => {
    const { a, b } = cluster();
    const codes = [];
    for (let i = 0; i < 300; i++) codes.push((await (i % 2 ? a : b).app.shorten({ url: `https://e.com/${i}` })).code);
    assert.equal(new Set(codes).size, 300);
    assert.ok(codes.every((c) => /^[0-9a-zA-Z]{7}$/.test(c)));
  });

  it('only one of 50 concurrent requests for the same alias wins (conditional insert)', async () => {
    const { a, b } = cluster();
    const results = await Promise.allSettled(Array.from({ length: 50 }, (_, i) => (i % 2 ? a : b).app.shorten({ url: `https://e.com/${i}`, alias: 'launch' })));
    assert.equal(results.filter((r) => r.status === 'fulfilled').length, 1);
    assert.ok(results.filter((r) => r.status === 'rejected').every((r) => r.reason.status === 409));
  });

  it('anomaly: check-then-insert loses an update when two requests race', async () => {
    const rows = new Map();
    const naiveCreate = async (alias, url) => {
      if (rows.has(alias)) return false; // check...
      await new Promise((resolve) => setImmediate(resolve)); // ...the other request runs here...
      rows.set(alias, url); // ...then insert, overwriting it
      return true;
    };
    const [x, y] = await Promise.all([naiveCreate('launch', 'https://mine.example'), naiveCreate('launch', 'https://theirs.example')]);
    assert.deepEqual([x, y], [true, true], 'both callers were told they own the alias');
    assert.equal(rows.get('launch'), 'https://theirs.example', 'the first owner silently lost their link');
  });

  it('expired links answer 410 and are never served from cache', async () => {
    const { clock, a } = cluster();
    const { code, expiresAt } = await a.app.shorten({ url: 'https://e.com/sale', ttlSeconds: 60 });
    assert.equal(expiresAt, new Date(clock.now() + 60_000).toISOString());
    assert.equal((await a.app.resolve(code)).status, 302);
    clock.advance(60_000);
    await assert.rejects(a.app.resolve(code), isHttp(410));
  });

  it('validates ttlSeconds', async () => {
    const { a } = cluster();
    for (const ttlSeconds of [0, -1, 1.5, '60', 10 ** 12]) await assert.rejects(a.app.shorten({ url: 'https://e.com', ttlSeconds }), isHttp(400));
  });

  it('deletion: 410 on the deleting instance at once, on others within the cache TTL', async () => {
    const { clock, a, b } = cluster();
    const { code } = await a.app.shorten({ url: 'https://e.com/x' });
    await b.app.resolve(code); // b caches it
    await a.app.remove(code);
    await assert.rejects(a.app.resolve(code), isHttp(410));
    assert.equal((await b.app.resolve(code)).status, 302, 'b still has it cached: bounded staleness');
    clock.advance(60_001);
    await assert.rejects(b.app.resolve(code), isHttp(410));
    await assert.rejects(a.app.remove(code), isHttp(404));
  });

  it('a deleted alias cannot be taken over by someone else', async () => {
    const { a } = cluster();
    await a.app.shorten({ url: 'https://good.example', alias: 'docs' });
    await a.app.remove('docs');
    await assert.rejects(a.app.shorten({ url: 'https://evil.example', alias: 'docs' }), isHttp(409));
  });

  it('a negative cache entry on another instance hides a new alias only until its TTL', async () => {
    const { clock, a, b } = cluster();
    await assert.rejects(b.app.resolve('promo-27'), isHttp(404)); // b caches "not found"
    await a.app.shorten({ url: 'https://e.com/promo', alias: 'promo-27' });
    assert.equal((await a.app.resolve('promo-27')).status, 302, 'read-your-writes on the creating instance');
    await assert.rejects(b.app.resolve('promo-27'), isHttp(404));
    clock.advance(5_001);
    assert.equal((await b.app.resolve('promo-27')).status, 302);
  });

  it('blocks domains on create and disables existing links at once', async () => {
    const { a, b } = cluster({ blockedDomains: ['evil.example'] });
    await assert.rejects(a.app.shorten({ url: 'https://login.evil.example/' }), isHttp(403));
    const { code } = await a.app.shorten({ url: 'https://soon-bad.example/' });
    assert.equal((await a.app.resolve(code)).status, 302);
    a.blocklist.add('soon-bad.example');
    await assert.rejects(a.app.resolve(code), isHttp(410));
    assert.equal((await b.app.resolve(code)).status, 302, 'the list is per instance: b must be told too');
  });

  it('refuses to shorten its own links (redirect loops)', async () => {
    const { a } = cluster();
    await assert.rejects(a.app.shorten({ url: 'https://sho.rt/abc1234' }), isHttp(400));
  });

  it('rate limits creates and redirects per IP and says when to retry', async () => {
    const { clock, a } = cluster({ limits: { createPerSec: 1, createBurst: 2, redirectPerSec: 5, redirectBurst: 5 } });
    const ip = '203.0.113.9';
    const { code } = await a.app.shorten({ url: 'https://e.com/1' }, { ip });
    await a.app.shorten({ url: 'https://e.com/2' }, { ip });
    await assert.rejects(a.app.shorten({ url: 'https://e.com/3' }, { ip }), (err) => err.status === 429 && err.headers['Retry-After'] === '1');
    await a.app.shorten({ url: 'https://e.com/3' }, { ip: '198.51.100.1' }); // another IP is fine
    for (let i = 0; i < 5; i++) await a.app.resolve(code, { ip });
    await assert.rejects(a.app.resolve(code, { ip }), isHttp(429));
    clock.advance(1000);
    assert.equal((await a.app.resolve(code, { ip })).status, 302);
  });

  it('stats takes from the redirect limit, so a scan cannot move to /stats', async () => {
    const { a } = cluster({ limits: { createPerSec: 1, createBurst: 2, redirectPerSec: 5, redirectBurst: 5 } });
    const ip = '203.0.113.9';
    for (let i = 0; i < 5; i++) await assert.rejects(a.app.stats(`scan${i}`, { ip }), isHttp(404));
    await assert.rejects(a.app.stats('scan5', { ip }), isHttp(429));
    await assert.rejects(a.app.resolve('scan6', { ip }), isHttp(429));
    assert.match(a.metrics.render(), /^rate_limited_total\{action="stats"\} 1$/m);
  });

  it('one pump counts every click, however many there are, and empties the broker log', async () => {
    const { a } = cluster();
    const { code } = await a.app.shorten({ url: 'https://e.com/busy' });
    for (let i = 0; i < 25_000; i++) a.producer.record(code);
    a.pump();
    assert.equal(a.analytics.summary(code).total, 25_000);
    assert.equal(a.consumer.lag(), 0);
    assert.equal(a.broker.log.length, 0);
  });

  it('clicks reach /stats through the pipeline (eventually consistent)', async () => {
    const { a, b } = cluster();
    const { code } = await a.app.shorten({ url: 'https://e.com/c' });
    for (let i = 0; i < 3; i++) await a.app.resolve(code, { referrer: 'https://news.example/x' });
    await b.app.resolve(code);
    assert.equal((await a.app.stats(code)).clicks.total, 0, 'not processed yet');
    a.pump();
    b.pump();
    const clicks = (await a.app.stats(code)).clicks;
    assert.equal(clicks.total, 4);
    assert.deepEqual(clicks.topReferrers, [{ referrer: 'news.example', clicks: 3 }, { referrer: 'direct', clicks: 1 }]);
  });

  it('hash-and-retry: same URL gets the same code, collisions retry with the next salt', async () => {
    const clock = new ManualClock(0);
    const metrics = new Registry();
    const app = new UrlShortener({ store: new TieredReadCache(new ShardedStore({ shards: 2, replication: 'sync' }), { clock }), codes: new HashCodes({ length: 2, maxAttempts: 20 }), analytics: new ClickAnalytics({ clock }), clock, metrics });
    const first = await app.shorten({ url: 'https://e.com/a' });
    const again = await app.shorten({ url: 'https://e.com/a' });
    assert.equal(again.code, first.code);
    assert.equal(again.deduplicated, true);
    const permanent = await app.shorten({ url: 'https://e.com/a', permanent: true });
    assert.equal(permanent.permanent, true, 'a 302 link is not handed to someone who asked for a 301');
    assert.notEqual(permanent.code, first.code);
    const codes = new Set([first.code, permanent.code]);
    for (let i = 0; i < 300; i++) codes.add((await app.shorten({ url: `https://e.com/${i}` })).code);
    assert.equal(codes.size, 302);
    assert.ok(metrics.counter('code_collision_retries_total', '').total() > 0, 'a 3,844-code space must collide');
  });
});
