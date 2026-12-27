/**
 * Named bug regressions. Each test is a bug that is easy to write in a BFF
 * (and was written while building this lesson, or is common in real ones);
 * the test fails if the bug comes back.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { FULL, ServiceClient } from '../../src/client.js';
import { VirtualScheduler } from '../../src/clock.js';
import { Registry } from '../../src/metrics.js';
import { MobileBff } from '../../src/mobile-bff.js';
import { bffMetrics, runScreen } from '../../src/observability.js';
import { CircuitBreaker, ConcurrencyLimiter } from '../../src/resilience.js';
import { routeOf } from '../../src/service.js';
import { WebBff } from '../../src/web-bff.js';
import { ctxOf, world } from '../helpers.js';

const client = (w, service, options = {}, deadlines = { default: 200 }, extra = {}) =>
  new ServiceClient({ service, transport: w.transport, timers: w.timers, deadlines, options: { ...FULL, ...options }, rand: () => 0.5, ...extra });

describe('regressions: batching and coalescing', () => {
  it('bug_batch_answer_mapped_by_position_gives_wrong_product', async () => {
    // The service sorts its answer and skips unknown ids, so item i is not key i.
    const w = world();
    const c = client(w, 'catalog');
    const r = await w.timers.settle(() => c.loadMany(ctxOf(w.timers), 'getMany', ['p0009', 'p9999', 'p0002']));
    assert.deepEqual(r.map((p) => p?.id ?? null), ['p0009', null, 'p0002']);
  });

  it('bug_impatient_waiter_cancels_shared_call_for_everyone', async () => {
    const w = world({ latency: { recommendations: 100 } });
    const c = client(w, 'recommendations');
    const impatient = ctxOf(w.timers, 50);
    const patient = ctxOf(w.timers, 1000);
    const args = { userId: 'ana', limit: 3 };
    const [a, b] = await w.timers.settle(() => Promise.allSettled([c.call(impatient, 'forUser', args), c.call(patient, 'forUser', args)]));
    assert.equal(a.status, 'rejected');
    assert.equal(a.reason.code, 'deadline');
    assert.equal(b.status, 'fulfilled', 'the patient caller still gets the shared answer');
    assert.equal(w.transport.stats.calls, 1);
  });

  it('bug_failed_call_is_remembered_by_singleflight_forever', async () => {
    let n = 0;
    const w = world({ fault: () => (n++ === 0 ? 'unavailable' : null) });
    const c = client(w, 'recommendations', { retry: null });
    const args = { userId: 'ana', limit: 3 };
    await assert.rejects(w.timers.settle(() => c.call(ctxOf(w.timers), 'forUser', args)));
    const ok = await w.timers.settle(() => c.call(ctxOf(w.timers), 'forUser', args));
    assert.equal(ok.ids.length, 3);
    assert.equal(w.transport.stats.calls, 2);
  });

  it('bug_error_answer_is_stored_in_shared_cache', async () => {
    let n = 0;
    const w = world({ fault: () => (n++ === 0 ? 'unavailable' : null) });
    const c = client(w, 'pricing', { retry: null, cacheTtlMs: { getMany: 10_000 } });
    await assert.rejects(w.timers.settle(() => c.load(ctxOf(w.timers), 'getMany', 'p0001')));
    assert.equal(c.cache.size, 0);
    const p = await w.timers.settle(() => c.load(ctxOf(w.timers), 'getMany', 'p0001'));
    assert.equal(p.productId, 'p0001');
  });

  it('bug_coalesced_read_ignores_read_your_writes_token', async () => {
    const w = world({ latency: { reviews: 50 } });
    const c = client(w, 'reviews');
    const before = ctxOf(w.timers);
    const first = c.load(before, 'summaries', 'p0001');
    await w.timers.run(1);
    const { version } = w.services.reviews.handle('add', { productId: 'p0001', userId: 'zoe', stars: 5, text: 'x', idempotencyKey: 'rw-1' });
    const after = ctxOf(w.timers, 1000, { minVersions: new Map([['reviews:p0001', version]]) });
    const [old, fresh] = await w.timers.settle(() => Promise.all([first, c.load(after, 'summaries', 'p0001')]));
    assert.equal(old.version, 1);
    assert.equal(fresh.version, version, 'the writer must not join the read that started before its write');
    assert.equal(w.transport.stats.calls, 2);
  });

  it('bug_slow_old_read_overwrites_a_newer_cached_copy', async () => {
    // The first read is slow (150 ms) and starts before the write; the reader
    // with the token starts after the write and is fast. The old answer lands last.
    let n = 0;
    const w = world({ latency: () => (n++ === 0 ? 150 : 10) });
    const c = client(w, 'reviews', { cacheTtlMs: { summaries: 5000 } });
    const slow = c.load(ctxOf(w.timers), 'summaries', 'p0001');
    await w.timers.run(50);
    const { version } = w.services.reviews.handle('add', { productId: 'p0001', userId: 'zoe', stars: 5, text: 'x', idempotencyKey: 'rw-3' });
    await w.timers.settle(() => c.load(ctxOf(w.timers, 1000, { minVersions: new Map([['reviews:p0001', version]]) }), 'summaries', 'p0001'));
    await slow;
    const other = await w.timers.settle(() => c.load(ctxOf(w.timers), 'summaries', 'p0001'));
    assert.equal(other.version, version, 'a cached copy never goes back to an older version');
    assert.equal(w.transport.stats.calls, 2, 'and it still comes from the cache');
  });

  it('bug_read_in_flight_undoes_the_invalidation_after_a_write', async () => {
    const w = world({ latency: (service, op) => (op === 'add' ? 10 : 100) });
    const bff = new WebBff({ transport: w.transport, timers: w.timers });
    const view = () => runScreen({ bff, method: 'product', query: { id: 'p0042', userId: 'ana' } });
    const slow = view(); // reads the reviews before the write, gets the answer after it
    await w.timers.run(60); // the service has read its data at 0.5 ms; the answer comes at about 101 ms
    const post = runScreen({ bff, method: 'addReview', query: { id: 'p0042', userId: 'zoe', stars: 5, text: 'New', idempotencyKey: 'rw-4' } });
    await w.timers.run(90);
    assert.equal((await post).status, 200, 'the write is done, the old read is still in flight');
    await w.timers.run(1000);
    const before = (await slow).body;
    const after = (await w.timers.settle(view)).body;
    assert.equal(after.rating.count, before.rating.count + 1);
    assert.equal(after.reviews.items[0].author, 'zoe');
  });
});

describe('regressions: deadlines, budgets and retries', () => {
  it('bug_slow_optional_section_turns_screen_into_504', async () => {
    const w = world({ latency: { catalog: 10, pricing: 5, reviews: 12, recommendations: 5000 } });
    const r = await w.timers.settle(() => runScreen({ bff: new WebBff({ transport: w.transport, timers: w.timers }), method: 'product', query: { id: 'p0042', userId: 'ana' } }));
    assert.equal(r.status, 200);
    assert.deepEqual(r.partial, ['similar']);
    assert.ok(r.ms <= 300);
  });

  it('bug_failed_card_ratings_are_not_reported_as_partial', async () => {
    // Call 1 is the page's own rating; call 2 the ratings of the twelve cards.
    let n = 0;
    const w = world({ fault: (service, op) => (op === 'summaries' && ++n >= 2 ? 'unavailable' : null) });
    const r = await w.timers.settle(() => runScreen({ bff: new WebBff({ transport: w.transport, timers: w.timers }), method: 'product', query: { id: 'p0042', userId: 'ana' } }));
    assert.equal(r.status, 200);
    assert.equal(r.body.similar.length, 12, 'the cards stay, only their ratings are missing');
    assert.ok(r.body.similar.every((x) => x.rating === null));
    assert.deepEqual(r.partial, ['similarRatings']);
  });

  it('bug_dependent_wave_gets_fresh_deadline_and_blows_the_budget', async () => {
    // Wave 2 (similar) depends on wave 1 (forUser). Each has its own 400 ms
    // deadline, but the screen's budget is 300 ms: wave 2 gets what is left.
    const w = world({ latency: { recommendations: 250 } });
    const c = client(w, 'recommendations', { coalescing: false }, { default: 400 });
    const ctx = ctxOf(w.timers, 300);
    let failedAt = null;
    await w.timers.settle(async () => {
      const first = await c.call(ctx, 'forUser', { userId: 'ana', limit: 1 });
      await c.call(ctx, 'similar', { productId: first.ids[0], limit: 3 }).catch((err) => {
        failedAt = w.timers.now();
        assert.equal(err.code, 'deadline');
      });
    });
    assert.equal(failedAt, 300);
  });

  it('bug_retry_without_time_left_adds_load', async () => {
    const w = world({ fault: () => 'unavailable' });
    const registry = new Registry();
    const c = client(w, 'pricing', { coalescing: false }, { default: 200 }, { metrics: bffMetrics(registry) });
    await assert.rejects(w.timers.settle(() => c.load(ctxOf(w.timers, 25), 'getMany', 'p0001')));
    assert.equal(w.transport.stats.calls, 1, 'no retry that could not finish in time');
    assert.match(registry.render(), /bff_retries_total\{bff="bff",downstream="pricing",result="no_time"\} 1/);
    await assert.rejects(w.timers.settle(() => c.load(ctxOf(w.timers, 1000), 'getMany', 'p0002')));
    assert.equal(w.transport.stats.calls, 3, 'with time left it does retry once');
  });

  it('bug_retry_storm_without_retry_budget', async () => {
    const w = world({ fault: () => 'unavailable' });
    const c = client(w, 'pricing', { coalescing: false, breaker: null });
    for (let i = 0; i < 100; i++) {
      await w.timers.settle(() => c.load(ctxOf(w.timers), 'getMany', `p${String(i + 1).padStart(4, '0')}`)).catch(() => {});
    }
    // At most 10 starting tokens + 10% of 100 first attempts: about 120 calls, not 200.
    assert.ok(w.transport.stats.calls <= 120, `${w.transport.stats.calls} calls`);
    assert.ok(c.retryBudget.denied >= 80);
  });
});

describe('regressions: writes and consistency', () => {
  it('bug_duplicate_review_post_creates_two_reviews', async () => {
    const w = world();
    const bff = new WebBff({ transport: w.transport, timers: w.timers });
    const q = { id: 'p0042', userId: 'zoe', stars: 5, text: 'Great', idempotencyKey: 'dup-1' };
    const before = w.services.reviews.handle('list', { productId: 'p0042', limit: 1 }).total;
    await w.timers.settle(() => runScreen({ bff, method: 'addReview', query: q }));
    await w.timers.settle(() => runScreen({ bff, method: 'addReview', query: q }));
    assert.equal(w.services.reviews.handle('list', { productId: 'p0042', limit: 1 }).total, before + 1);
  });

  it('bug_reused_idempotency_key_drops_a_different_review', async () => {
    const w = world();
    const bff = new WebBff({ transport: w.transport, timers: w.timers });
    const q = { id: 'p0042', userId: 'zoe', stars: 5, text: 'Great', idempotencyKey: 'mix-1' };
    const post = (query) => w.timers.settle(() => runScreen({ bff, method: 'addReview', query }));
    assert.equal((await post(q)).status, 200);
    // The same key with another product, other stars or another text is not a retry.
    for (const other of [{ id: 'p0043' }, { stars: 1 }, { text: 'Broke after a day' }]) {
      const r = await post({ ...q, ...other });
      assert.equal(r.status, 422, JSON.stringify(other));
      assert.equal(r.body.consistencyToken, undefined);
    }
    assert.equal((await post(q)).body.duplicate, true, 'a real retry is still a duplicate');
    // A client's mistake says nothing about the health of the reviews service.
    for (let i = 0; i < 20; i++) await post({ ...q, stars: 1 });
    assert.equal(bff.clients.reviews.breaker.state, 'closed');
  });

  it('bug_stale_review_summary_after_own_write_on_another_instance', async () => {
    const w = world();
    const a = new WebBff({ transport: w.transport, timers: w.timers });
    const b = new WebBff({ transport: w.transport, timers: w.timers });
    const view = async (bff, minVersions) =>
      (await w.timers.settle(() => runScreen({ bff, method: 'product', query: { id: 'p0042', userId: 'zoe' }, req: { minVersions } }))).body.rating.count;
    const count = await view(b);
    const post = await w.timers.settle(() => runScreen({ bff: a, method: 'addReview', query: { id: 'p0042', userId: 'zoe', stars: 4, text: 'Fine', idempotencyKey: 'rw-2' } }));
    const [, key, version] = post.body.consistencyToken.split(':');
    assert.equal(await view(b), count, 'without the token B serves its cached copy (the anomaly)');
    assert.equal(await view(b, new Map([[`reviews:${key}`, Number(version)]])), count + 1);
  });
});

describe('regressions: input, metrics and protection', () => {
  it('bug_malformed_cursor_reaches_the_catalog', async () => {
    const w = world();
    const bff = new MobileBff({ transport: w.transport, timers: w.timers });
    for (const o of [-5, 1e9, 1.5, 'x']) {
      const cursor = Buffer.from(JSON.stringify({ o })).toString('base64url');
      const r = await w.timers.settle(() => runScreen({ bff, method: 'home', query: { userId: 'ana', cursor } }));
      assert.equal(r.status, 400, `cursor offset ${o}`);
    }
    assert.equal(w.transport.stats.calls, 0, 'nothing reaches the catalog');
  });

  it('bug_product_id_in_metric_labels_explodes_series', async () => {
    assert.equal(routeOf('/web/products/p0042'), 'web_product');
    assert.equal(routeOf('/mobile/v2/products/p1234'), 'mobile_v2_product');
    assert.equal(routeOf('/no/such/p0042/path'), 'other');
    const w = world();
    const registry = new Registry();
    const m = bffMetrics(registry);
    const bff = new MobileBff({ transport: w.transport, timers: w.timers, metrics: m });
    for (let i = 1; i <= 20; i++) {
      await w.timers.settle(() => runScreen({ bff, method: 'product', query: { id: `p${String(i).padStart(4, '0')}`, userId: `u${i}` }, metrics: m, screen: 'mobile_v2_product' }));
    }
    const text = registry.render();
    assert.doesNotMatch(text, /p00\d\d|"u\d+"/);
    assert.equal(text.split('\n').filter((l) => l.startsWith('bff_screens_total{')).length, 1);
  });

  it('bug_aborted_waiter_keeps_its_place_in_the_limiter_queue', async () => {
    const limiter = new ConcurrencyLimiter({ maxInFlight: 1, maxQueue: 2 });
    const release = await limiter.acquire();
    const ac = new AbortController();
    const gaveUp = limiter.acquire(ac.signal);
    const next = limiter.acquire();
    ac.abort();
    await assert.rejects(gaveUp, /gave up/);
    assert.equal(limiter.queue.length, 1);
    release();
    const r2 = await next;
    assert.equal(limiter.inFlight, 1);
    r2();
    assert.equal(limiter.inFlight, 0);
  });

  it('bug_half_open_breaker_lets_a_flood_through', async () => {
    const t = new VirtualScheduler();
    const b = new CircuitBreaker(t, { window: 10, minCalls: 4, failureRatio: 0.5, openMs: 1000, probes: 1 });
    for (let i = 0; i < 4; i++) b.record(false);
    assert.equal(b.state, 'open');
    await t.run(1000);
    const allowed = Array.from({ length: 20 }, () => b.allow()).filter(Boolean).length;
    assert.equal(allowed, 1, 'one probe, not twenty');
    b.record(true);
    assert.equal(b.state, 'closed');
  });

  it('bug_answer_from_before_the_trip_closes_a_half_open_breaker', async () => {
    // One recommendations call takes 1.5 s; meanwhile others fail and open the
    // breaker, and the first probe is out when the old call succeeds.
    const latency = (service, op, args) => ({ slow: 1500, probe: 1000 })[args.userId] ?? 1;
    const w = world({ latency, fault: (service, op, args) => (args.userId === 'slow' ? null : 'unavailable') });
    const c = client(w, 'recommendations', { retry: null, breaker: { window: 10, minCalls: 4, failureRatio: 0.5, openMs: 1000 } }, { default: 5000 });
    const call = (userId) => c.call(ctxOf(w.timers, 5000), 'forUser', { userId, limit: 1 }).then(() => 'ok', (err) => err.code);
    const slow = call('slow');
    const failing = [1, 2, 3, 4].map((i) => call(`u${i}`));
    await w.timers.run(100);
    assert.deepEqual(await Promise.all(failing), Array(4).fill('unavailable'));
    assert.equal(c.breaker.state, 'open');
    await w.timers.run(1200);
    const probe = call('probe');
    await w.timers.run(1600);
    assert.equal(await slow, 'ok');
    assert.equal(c.breaker.state, 'half_open', 'only the probe decides');
    assert.equal(await call('x'), 'circuit_open');
    await w.timers.run(3000);
    assert.equal(await probe, 'unavailable');
    assert.equal(c.breaker.state, 'open');
  });
});
