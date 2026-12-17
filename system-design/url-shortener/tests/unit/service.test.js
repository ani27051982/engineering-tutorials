/**
 * Unit tests for service.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { ClickAnalytics } from '../../src/analytics.js';
import { ManualClock } from '../../src/clock.js';
import { HttpError, UrlShortener, validateTargetUrl } from '../../src/service.js';
import { CachedStore, SlowStore } from '../../src/store.js';

/** UrlShortener with a fake ID source, so codes are predictable. */
function makeApp() {
  let next = 1000n;
  const clock = new ManualClock(Date.UTC(2026, 0, 2));
  const app = new UrlShortener({
    store: new CachedStore(new SlowStore()),
    ids: { next: () => next++ },
    analytics: new ClickAnalytics({ clock }),
    clock,
    baseUrl: 'https://sho.rt/',
  });
  return app;
}

const isHttp = (status) => (err) => err instanceof HttpError && err.status === status;

describe('validateTargetUrl', () => {
  it('accepts http and https', () => {
    assert.equal(validateTargetUrl('https://example.com'), 'https://example.com/');
    assert.equal(validateTargetUrl('http://example.com/a?b=c'), 'http://example.com/a?b=c');
  });

  it('rejects other schemes, junk and very long URLs', () => {
    for (const bad of ['javascript:alert(1)', 'data:text/html,hi', 'ftp://x', '/relative', '', 42, 'https://x/' + 'a'.repeat(3000)]) {
      assert.throws(() => validateTargetUrl(bad), isHttp(400), String(bad).slice(0, 30));
    }
  });
});

describe('UrlShortener', () => {
  it('creates base62 codes from IDs', async () => {
    const app = makeApp();
    const link = await app.shorten({ url: 'https://example.com/page' });
    assert.deepEqual(link, {
      code: 'g8', // 1000 = 16*62 + 8
      url: 'https://example.com/page',
      permanent: false,
      createdAt: '2026-01-02T00:00:00.000Z',
      shortUrl: 'https://sho.rt/g8',
    });
  });

  it('honours custom aliases and rejects taken, reserved or malformed ones', async () => {
    const app = makeApp();
    assert.equal((await app.shorten({ url: 'https://a.example', alias: 'my-link' })).code, 'my-link');
    await assert.rejects(app.shorten({ url: 'https://b.example', alias: 'my-link' }), isHttp(409));
    await assert.rejects(app.shorten({ url: 'https://b.example', alias: 'Stats' }), isHttp(400));
    await assert.rejects(app.shorten({ url: 'https://b.example', alias: 'a b' }), isHttp(400));
    await assert.rejects(app.shorten({ url: 'https://b.example', alias: 'ab' }), isHttp(400));
    await assert.rejects(app.shorten({ url: 'https://b.example', permanent: 'yes' }), isHttp(400));
  });

  it('resolves with 302 by default and 301 for permanent links, counting clicks', async () => {
    const app = makeApp();
    const temp = await app.shorten({ url: 'https://t.example' });
    const perm = await app.shorten({ url: 'https://p.example', permanent: true });
    assert.deepEqual(await app.resolve(temp.code), { url: 'https://t.example/', status: 302 });
    assert.deepEqual(await app.resolve(perm.code, { referrer: 'https://r.example/x' }), { url: 'https://p.example/', status: 301 });
    const stats = await app.stats(perm.code);
    assert.equal(stats.clicks.total, 1);
    assert.deepEqual(stats.clicks.topReferrers, [{ referrer: 'r.example', clicks: 1 }]);
  });

  it('404s unknown and impossible codes without counting them', async () => {
    const app = makeApp();
    await assert.rejects(app.resolve('zzzz'), isHttp(404));
    await assert.rejects(app.resolve('../etc'), isHttp(404));
    await assert.rejects(app.stats('nope!'), isHttp(404));
    assert.equal(app.analytics.summary('zzzz').total, 0);
    assert.equal(app.store.store.reads, 1, 'only the well-formed code reached the database');
  });
});
