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
import { CachedStore, SlowStore, StoreUnavailableError } from '../../src/store.js';
import { DomainBlocklist, RateLimiter } from '../../src/abuse.js';
import { ClickBroker, ClickConsumer, ClickProducer } from '../../src/clicks.js';
import { DurableCounter, RangeAllocator, RangeIdSource } from '../../src/keygen.js';
import { TieredReadCache } from '../../src/readcache.js';
import { ShardedStore } from '../../src/sharding.js';
import { Registry } from '../../src/metrics.js';

/** A store whose reads answer with the row as it was when they started, but only after release(). */
class HeldStore extends SlowStore {
  #open;
  #gate = new Promise((resolve) => (this.#open = resolve));

  async get(code) {
    const row = this.rows.get(code);
    await this.#gate;
    return row ? { ...row } : null;
  }

  release() {
    this.#open();
  }
}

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

  it('x_forwarded_for_takes_the_entry_the_proxy_appended_not_the_one_the_client_typed', () => {
    // A proxy appends the address it saw. The first entry is whatever the
    // client sent, so using it gave every request a rate-limit bucket of its own.
    const from = (header) => clientIp({ headers: { 'x-forwarded-for': header }, socket: { remoteAddress: '10.0.0.9' } }, true);
    assert.equal(from('9.9.9.9, 1.2.3.4'), '1.2.3.4');
    assert.equal(from('8.8.8.8, 7.7.7.7,1.2.3.4'), '1.2.3.4');
    assert.equal(from('1.2.3.4, '), '10.0.0.9', 'an empty last entry falls back to the connection');
  });

  it('restarted_app_server_does_not_reuse_click_event_ids', () => {
    // Ids were instance id + a counter from 0, so after a restart the
    // consumer threw real clicks away as duplicates of the ones before it.
    const clock = new ManualClock(0);
    const broker = new ClickBroker();
    const analytics = new ClickAnalytics({ clock });
    const consumer = new ClickConsumer({ broker, analytics });
    for (const clicks of [30, 50]) {
      const producer = new ClickProducer({ broker, clock, instanceId: 'web-1' }); // a new process, the same name
      for (let i = 0; i < clicks; i++) producer.record('abcd');
      producer.flush();
      consumer.poll();
    }
    assert.equal(consumer.duplicates, 0);
    assert.equal(analytics.summary('abcd').total, 80);
  });

  it('click_is_not_lost_when_the_analytics_store_fails', () => {
    // The event id was remembered before the count was stored, so the next
    // poll skipped the event as a duplicate.
    const clock = new ManualClock(0);
    const broker = new ClickBroker();
    const analytics = new ClickAnalytics({ clock });
    let down = true;
    const store = {
      record: (...args) => {
        if (down) throw new Error('analytics store down');
        analytics.record(...args);
      },
    };
    const producer = new ClickProducer({ broker, clock, batchSize: 5 });
    const consumer = new ClickConsumer({ broker, analytics: store });
    for (let i = 0; i < 10; i++) producer.record('abcd');
    for (let i = 0; i < 4; i++) assert.equal(consumer.poll(), 0);
    assert.equal(consumer.errors, 4);
    assert.equal(consumer.lag(), 10, 'nothing was committed');
    down = false;
    consumer.poll();
    assert.equal(analytics.summary('abcd').total, 10);
    assert.equal(consumer.duplicates, 0);
  });

  it('allocator_outage_does_not_waste_the_ids_that_are_left', () => {
    // The early fetch of the next range threw after an id was taken, so all
    // creates failed at the 10% mark and each failure burned a good id.
    const allocator = new RangeAllocator({ rangeSize: 100 });
    const source = new RangeIdSource({ allocator, serverId: 'a' });
    const allocate = allocator.allocate.bind(allocator);
    for (let i = 0; i < 89; i++) source.next();
    let calls = 0;
    allocator.allocate = () => {
      calls++;
      throw new Error('allocator down');
    };
    const ids = [];
    for (let i = 0; i < 11; i++) ids.push(source.next());
    assert.deepEqual(ids, Array.from({ length: 11 }, (_, i) => BigInt(89 + i)));
    assert.ok(calls < 20, `the allocator is not asked on every create: ${calls}`);
    assert.throws(() => source.next(), StoreUnavailableError, 'now there is really nothing left');
    allocator.allocate = allocate;
    assert.equal(source.next(), 100n, 'and it recovers by itself');
  });

  it('snowflake_does_not_restart_the_sequence_when_the_wait_for_the_next_millisecond_fails', () => {
    // The sequence was set to 0 before the wait. If the wait threw, the
    // next calls in the same millisecond handed out ids 1, 2, 3... again.
    const clock = new ManualClock(DEFAULT_EPOCH_MS + 10);
    const gen = new SnowflakeGenerator({ workerId: 1, clock, maxSpins: 3 });
    const seen = new Set();
    for (let i = 0; i <= MAX_SEQUENCE; i++) seen.add(gen.next());
    for (let i = 0; i < 5; i++) assert.throws(() => gen.next(), /did not advance/);
    clock.advance(1);
    const id = gen.next();
    assert.ok(!seen.has(id));
  });

  it('clock_stepping_back_does_not_lock_clients_out', () => {
    // Negative elapsed time took tokens away: after a one-hour step back
    // every client with a bucket got 429 for an hour.
    const clock = new ManualClock(3_600_000);
    const limiter = new RateLimiter({ ratePerSec: 1, burst: 5, clock });
    assert.equal(limiter.take('ip').allowed, true);
    clock.set(0);
    assert.equal(limiter.take('ip').allowed, true);
  });

  it('clock_stepping_back_does_not_hold_back_clicks', () => {
    // The end of the retry wait was an hour away after the step, and the
    // buffer dropped clicks until then.
    const clock = new ManualClock(3_600_000);
    const broker = new ClickBroker();
    const producer = new ClickProducer({ broker, clock, rand: () => 0.99 });
    broker.failNext = 1;
    producer.record('abcd');
    assert.equal(producer.flush(), 0);
    clock.set(0);
    producer.tick();
    assert.equal(broker.log.length, 1);
  });

  it('deleted_link_is_not_revived_by_a_lagging_follower', async () => {
    // The follower still had the live row, and the instance that had just
    // deleted the link cached that answer for the whole TTL.
    const clock = new ManualClock(0);
    const db = new ShardedStore({ shards: 2, followers: 2, replication: 'manual', clock });
    const cache = new TieredReadCache(db, { clock, ttlMs: 60_000 });
    await cache.insert({ code: 'phish01', url: 'https://bad.example/' });
    db.replicate();
    await cache.get('phish01');
    await cache.delete('phish01');
    assert.equal(db.lag(), 1);
    assert.equal((await cache.get('phish01')).deleted, true);
    assert.equal(await cache.delete('phish01'), false, 'a second delete finds nothing');
    assert.equal((await cache.get('phish01')).deleted, true, 'and does not forget the first one');
    db.replicate();
    clock.advance(60_001);
    assert.equal((await cache.get('phish01')).deleted, true);
  });

  for (const [name, make] of [
    ['tiered_read_cache', (db) => new TieredReadCache(db, { clock: new ManualClock(0) })],
    ['cached_store', (db) => new CachedStore(db)],
  ]) {
    it(`${name}_does_not_cache_a_read_that_a_delete_overtook`, async () => {
      // The read started before the delete and came back after it: the
      // deleted link went into the cache that had just been cleared.
      const db = new HeldStore();
      await db.insert({ code: 'gone1', url: 'https://e.com' });
      const cache = make(db);
      const slowRead = cache.get('gone1');
      await cache.delete('gone1');
      db.release();
      await slowRead;
      assert.equal((await cache.get('gone1')).deleted, true);
    });
  }

  it('alias_created_during_a_lookup_is_visible_at_once', async () => {
    // The lookup that was under way wrote "not found" after create had
    // cleared it, so the creator got 404 for the negative TTL.
    const db = new HeldStore();
    const cache = new TieredReadCache(db, { clock: new ManualClock(0) });
    const probe = cache.get('promo-9');
    await cache.insert({ code: 'promo-9', url: 'https://e.com/p' });
    db.release();
    assert.equal(await probe, null);
    assert.equal((await cache.get('promo-9')).url, 'https://e.com/p');
  });

  it('expired_link_is_cached_as_expired_instead_of_read_on_every_click', async () => {
    // Its cache entry ended at the link's own expiry, so in the past: an old
    // campaign link that is still clicked cost one database read per click.
    const clock = new ManualClock(0);
    const db = new SlowStore();
    await db.insert({ code: 'sale1', url: 'https://e.com', expiresAt: new Date(1000).toISOString() });
    const app = new UrlShortener({ store: new TieredReadCache(db, { clock }), analytics: new ClickAnalytics({ clock }), clock });
    clock.advance(5000);
    for (let i = 0; i < 20; i++) await assert.rejects(app.resolve('sale1'), (err) => err.status === 410);
    assert.equal(db.reads, 1);
  });

  it('generated_code_that_is_taken_as_an_alias_does_not_answer_409', async () => {
    // Aliases and generated codes share one name space. The user who gave
    // no alias was told that one "is already taken".
    const store = new CachedStore(new SlowStore());
    const next = ['taken01', 'taken02', 'free003'];
    const a = new UrlShortener({ store, codes: { next: () => next.shift() ?? 'taken01' }, analytics: new ClickAnalytics() });
    await a.shorten({ url: 'https://squatter.example', alias: 'taken01' });
    await a.shorten({ url: 'https://squatter.example', alias: 'taken02' });
    assert.equal((await a.shorten({ url: 'https://example.com' })).code, 'free003');
    assert.equal(a.metrics.counter('code_collision_retries_total', '').total(), 2);
    await assert.rejects(a.shorten({ url: 'https://example.com' }), (err) => err.status === 503, 'gives up after a few tries');
  });

  it('url_that_grows_when_percent_encoded_is_still_capped', async () => {
    // 2,048 characters outside ASCII became an 18,000 character Location
    // header, which clients refuse.
    const url = 'https://example.com/' + '\u20ac'.repeat(2000);
    await assert.rejects(app().shorten({ url }), (err) => err.status === 400);
  });

  it('own_host_with_a_trailing_dot_is_still_a_redirect_loop', async () => {
    const a = new UrlShortener({ store: new CachedStore(new SlowStore()), ids: { next: () => 1n }, analytics: new ClickAnalytics(), baseUrl: 'https://sho.rt' });
    await assert.rejects(a.shorten({ url: 'https://sho.rt./loop', alias: 'loop' }), (err) => err.status === 400);
  });

  it('blocklist_rule_with_international_letters_matches', () => {
    // URLs carry the "xn--" form of such a name, the rule did not.
    const list = new DomainBlocklist(['b\u00fccher.example']);
    assert.ok(list.match('https://shop.b\u00fccher.example/x'));
    list.remove('.B\u00dcCHER.example.');
    assert.equal(list.match('https://b\u00fccher.example/x'), null, 'remove takes the same spellings as add');
  });

  it('made_up_referrers_cannot_grow_the_analytics_without_limit', () => {
    const analytics = new ClickAnalytics({ clock: new ManualClock(0) });
    for (let i = 0; i < 5000; i++) analytics.record('abcd', { referrer: `https://r${i}.example/` });
    analytics.record('abcd', { referrer: 'https://r1.example/' });
    assert.equal(analytics.byCode.get('abcd').referrers.size, 1001, '1,000 hosts and "other"');
    assert.deepEqual(analytics.summary('abcd').topReferrers.slice(0, 2), [{ referrer: 'other', clicks: 4000 }, { referrer: 'r1.example', clicks: 2 }]);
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
