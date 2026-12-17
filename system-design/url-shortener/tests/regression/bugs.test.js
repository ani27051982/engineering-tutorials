/**
 * Named regressions: each test guards against a specific bug that is easy
 * to reintroduce. The test name says which one.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { ClickAnalytics } from '../../src/analytics.js';
import * as base62 from '../../src/base62.js';
import { ManualClock } from '../../src/clock.js';
import { LRUCache } from '../../src/lru.js';
import { HttpError, UrlShortener, createHandler } from '../../src/service.js';
import { ClockMovedBackwardsError, DEFAULT_EPOCH_MS, MAX_SEQUENCE, SnowflakeGenerator } from '../../src/snowflake.js';
import { CachedStore, SlowStore } from '../../src/store.js';

function app() {
  const clock = new ManualClock(DEFAULT_EPOCH_MS + 5_000);
  return new UrlShortener({
    store: new CachedStore(new SlowStore()),
    ids: new SnowflakeGenerator({ workerId: 1, clock }),
    analytics: new ClickAnalytics({ clock }),
    clock,
  });
}

describe('bug regressions', () => {
  it('base62_encode_zero_returns_0_not_empty_string', () => {
    // The naive "while (n > 0)" loop returns "" for 0, which then becomes
    // the URL "/" and redirects the home page.
    assert.equal(base62.encode(0), '0');
    assert.equal(base62.decode('0'), 0n);
  });

  it('base62_keeps_precision_above_2_pow_53', () => {
    // With Number arithmetic 2^53 + 1 silently becomes 2^53, so two
    // different Snowflake IDs map to the same short code.
    const a = 2n ** 53n;
    const b = 2n ** 53n + 1n;
    assert.notEqual(base62.encode(a), base62.encode(b));
    assert.equal(base62.decode(base62.encode(b)), b);
  });

  it('snowflake_sequence_overflow_does_not_repeat_ids', () => {
    // Wrapping the 12-bit sequence within one millisecond reissues ID #0.
    let reads = 0;
    const clock = { now: () => DEFAULT_EPOCH_MS + (reads++ <= MAX_SEQUENCE + 2 ? 10 : 11) };
    const gen = new SnowflakeGenerator({ workerId: 2, clock, maxSpins: 100 });
    const seen = new Set();
    for (let i = 0; i < MAX_SEQUENCE + 10; i++) {
      const id = gen.next();
      assert.ok(!seen.has(id), `duplicate id at ${i}`);
      seen.add(id);
    }
  });

  it('snowflake_clock_moving_backwards_throws_instead_of_duplicating', () => {
    const clock = new ManualClock(DEFAULT_EPOCH_MS + 100);
    const gen = new SnowflakeGenerator({ workerId: 0, clock });
    gen.next();
    clock.advance(-1);
    assert.throws(() => gen.next(), ClockMovedBackwardsError);
  });

  it('lru_get_refreshes_recency_so_hot_links_are_not_evicted', () => {
    // Without the delete+set in get(), the cache is FIFO: the most clicked
    // link, inserted first, is the first one evicted.
    const cache = new LRUCache(2);
    cache.set('hot', 1);
    cache.set('cold', 2);
    cache.get('hot');
    cache.set('new', 3);
    assert.equal(cache.get('hot'), 1);
    assert.equal(cache.get('cold'), undefined);
  });

  it('javascript_and_data_urls_are_rejected', async () => {
    const a = app();
    for (const url of ['javascript:alert(document.cookie)', 'JAVASCRIPT:alert(1)', 'data:text/html,<script>1</script>']) {
      await assert.rejects(a.shorten({ url }), (err) => err instanceof HttpError && err.status === 400);
    }
  });

  it('not_found_lookups_are_not_cached_so_new_aliases_resolve', async () => {
    // Negative caching made an alias probed before creation 404 until evicted.
    const a = app();
    await assert.rejects(a.resolve('promo-2027'), (err) => err.status === 404);
    await a.shorten({ url: 'https://example.com/promo', alias: 'promo-2027' });
    assert.equal((await a.resolve('promo-2027')).url, 'https://example.com/promo');
  });

  it('alias_cannot_shadow_the_stats_route', async () => {
    await assert.rejects(app().shorten({ url: 'https://example.com', alias: 'stats' }), (err) => err.status === 400);
  });

  it('temporary_redirects_are_not_cacheable_so_clicks_are_counted', async () => {
    // A 302 sent with a long max-age lets browsers skip the server on
    // repeat clicks, so analytics silently undercount.
    const a = app();
    const { code } = await a.shorten({ url: 'https://example.com' });
    const headers = {};
    const res = {
      writeHead: (status, h) => Object.assign(headers, h, { status }),
      setHeader: () => {},
      end: () => {},
    };
    await createHandler(a)({ method: 'GET', url: `/${code}`, headers: {} }, res);
    assert.equal(headers.status, 302);
    assert.equal(headers['Cache-Control'], 'private, no-store');
  });
});
