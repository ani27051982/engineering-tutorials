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
import { HttpError, UrlShortener, clientIp, createHandler } from '../../src/service.js';
import { ClockMovedBackwardsError, DEFAULT_EPOCH_MS, MAX_SEQUENCE, SnowflakeGenerator } from '../../src/snowflake.js';
import { CachedStore, SlowStore } from '../../src/store.js';
import { DomainBlocklist } from '../../src/abuse.js';
import { ClickBroker, ClickConsumer, ClickProducer } from '../../src/clicks.js';
import { DurableCounter, RangeAllocator } from '../../src/keygen.js';
import { TieredReadCache } from '../../src/readcache.js';
import { ShardedStore } from '../../src/sharding.js';
import { Registry } from '../../src/metrics.js';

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

describe('bug regressions at scale', () => {
  it('negative_cache_entries_cannot_evict_hot_links_during_a_scan', async () => {
    // With one shared LRU for found and not-found entries, a scan of random
    // codes pushed every hot link out and sent all traffic to the database.
    const db = new SlowStore();
    await db.insert({ code: 'hot1', url: 'https://e.com' });
    const cache = new TieredReadCache(db, { clock: new ManualClock(0), capacity: 10, negativeCapacity: 10 });
    await cache.get('hot1');
    for (let i = 0; i < 500; i++) await cache.get(`scan${i}`);
    const reads = db.reads;
    await cache.get('hot1');
    assert.equal(db.reads, reads);
  });

  it('deleted_alias_cannot_be_reregistered_by_someone_else_link_hijack', async () => {
    // Deleting the row (instead of a tombstone) let anyone claim a popular
    // alias after its owner removed it, and old links pointed at them.
    const store = new ShardedStore({ shards: 2, replication: 'sync' });
    await store.insert({ code: 'docs', url: 'https://good.example' });
    await store.delete('docs');
    await assert.rejects(store.insert({ code: 'docs', url: 'https://evil.example' }));
  });

  it('cached_link_is_not_served_after_its_own_expiry', async () => {
    // The cache TTL (minutes) outlived a link that expired in seconds.
    const clock = new ManualClock(0);
    const db = new SlowStore();
    await db.insert({ code: 'brief', url: 'https://e.com', expiresAt: new Date(1000).toISOString() });
    const app = new UrlShortener({ store: new TieredReadCache(db, { clock, ttlMs: 300_000 }), ids: { next: () => 1n }, analytics: new ClickAnalytics({ clock }), clock });
    await app.resolve('brief');
    clock.advance(1000);
    await assert.rejects(app.resolve('brief'), (err) => err.status === 410);
  });

  it('follower_miss_is_confirmed_on_primary_so_new_links_do_not_404', async () => {
    // Reading only followers made a link 404 for the replication lag right
    // after it was created (the creator usually clicks it at once).
    const store = new ShardedStore({ shards: 2, followers: 2, replication: 'manual' });
    await store.insert({ code: 'new1', url: 'https://e.com' });
    assert.ok(await store.get('new1'));
  });

  it('redelivered_click_events_are_deduplicated_not_double_counted', () => {
    const clock = new ManualClock(0);
    const broker = new ClickBroker();
    const analytics = new ClickAnalytics({ clock });
    const producer = new ClickProducer({ broker, clock, batchSize: 5, rand: () => 0 });
    const consumer = new ClickConsumer({ broker, analytics });
    broker.loseAckNext = 1;
    for (let i = 0; i < 5; i++) producer.record('abcd');
    producer.flush();
    consumer.poll({ crashBeforeCommit: true });
    consumer.poll();
    assert.equal(analytics.summary('abcd').total, 5);
  });

  it('click_is_counted_in_its_event_time_day_not_the_processing_day', () => {
    const clock = new ManualClock(Date.UTC(2026, 0, 1, 23, 59, 59, 900));
    const broker = new ClickBroker();
    const analytics = new ClickAnalytics({ clock });
    const producer = new ClickProducer({ broker, clock, batchSize: 1 });
    producer.record('abcd');
    clock.advance(1000);
    new ClickConsumer({ broker, analytics }).poll();
    assert.deepEqual(analytics.summary('abcd').byDay, { '2026-01-01': 1 });
  });

  it('kgs_allocator_restart_never_reissues_a_range', () => {
    // Handing out the range before persisting the new high-water mark gave
    // the same range to two servers after an allocator crash.
    const durable = new DurableCounter();
    const a = new RangeAllocator({ rangeSize: 100, durable });
    a.failAfterPersist = 1;
    assert.throws(() => a.allocate('x'));
    const b = new RangeAllocator({ rangeSize: 100, durable });
    assert.equal(b.allocate('y').start, 100);
  });

  it('blocked_domain_with_trailing_dot_or_uppercase_is_still_blocked', () => {
    const list = new DomainBlocklist(['evil.example']);
    assert.ok(list.match('https://EVIL.example./x'));
  });

  it('x_forwarded_for_is_ignored_unless_the_proxy_is_trusted', () => {
    // Trusting the header everywhere let any client choose its own "IP"
    // and dodge the per-IP rate limit.
    const req = { headers: { 'x-forwarded-for': '1.2.3.4' }, socket: { remoteAddress: '10.0.0.9' } };
    assert.equal(clientIp(req, false), '10.0.0.9');
    assert.equal(clientIp(req, true), '1.2.3.4');
  });

  it('metrics_route_label_is_bounded_not_the_raw_path', async () => {
    // Using the request path as a label created one time series per short
    // code: millions of series and an out-of-memory Prometheus.
    const metrics = new Registry();
    const a = new UrlShortener({ store: new CachedStore(new SlowStore()), ids: { next: () => 1n }, analytics: new ClickAnalytics(), metrics });
    const res = { writeHead() {}, setHeader() {}, end() {} };
    for (let i = 0; i < 50; i++) await createHandler(a)({ method: 'GET', url: `/code${i}`, headers: {} }, res);
    const series = metrics.render().split('\n').filter((l) => l.startsWith('http_requests_total{'));
    assert.deepEqual(series, ['http_requests_total{route="redirect",status="404"} 50']);
  });
});
