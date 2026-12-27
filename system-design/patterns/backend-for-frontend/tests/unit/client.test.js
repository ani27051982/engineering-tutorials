/**
 * Unit tests for ServiceClient: batching, coalescing, caches, deadlines,
 * retries, contracts, limiter and breaker.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { FULL, NAIVE, ServiceClient } from '../../src/client.js';
import { Registry } from '../../src/metrics.js';
import { bffMetrics } from '../../src/observability.js';
import { ctxOf, world } from '../helpers.js';

const make = (w, service, options = FULL, extra = {}) => new ServiceClient({ service, transport: w.transport, timers: w.timers, deadlines: { default: 200 }, options, rand: () => 0.5, ...extra });

describe('ServiceClient batching (DataLoader)', () => {
  it('turns many loads in one tick into one batch call, results aligned with the ids', async () => {
    const w = world();
    const c = make(w, 'pricing');
    const ctx = ctxOf(w.timers);
    const prices = await w.timers.settle(() => c.loadMany(ctx, 'getMany', ['p0009', 'p0002', 'p0005']));
    assert.deepEqual(prices.map((p) => p.productId), ['p0009', 'p0002', 'p0005']);
    assert.equal(w.transport.stats.calls, 1);
    assert.equal(w.transport.stats.keys, 3);
  });

  it('answers null for unknown ids and splits batches at maxBatch', async () => {
    const w = world();
    const c = make(w, 'catalog', { ...FULL, maxBatch: 2 });
    const ctx = ctxOf(w.timers);
    const r = await w.timers.settle(() => c.loadMany(ctx, 'getMany', ['p0001', 'p9999', 'p0003']));
    assert.equal(r[1], null);
    assert.equal(r[2].id, 'p0003');
    assert.equal(w.transport.stats.calls, 2);
  });

  it('without batching, every key is its own call (the N+1 pattern)', async () => {
    const w = world();
    const c = make(w, 'pricing', NAIVE);
    await w.timers.settle(() => c.loadMany(ctxOf(w.timers), 'getMany', ['p0001', 'p0002', 'p0003']));
    assert.equal(w.transport.stats.calls, 3);
  });

  it('the per-request cache answers a key asked twice in one request', async () => {
    const w = world();
    const c = make(w, 'catalog', NAIVE);
    const ctx = ctxOf(w.timers);
    await w.timers.settle(() => Promise.all([c.load(ctx, 'getMany', 'p0001'), c.load(ctx, 'getMany', 'p0001')]));
    assert.equal(w.transport.stats.calls, 1);
    assert.equal(ctx.stats.keys.request_cache, 1);
  });
});

describe('ServiceClient coalescing and the shared cache', () => {
  it('two requests asking for the same key at once share one call', async () => {
    const w = world();
    const c = make(w, 'catalog', { ...FULL, sharedCache: false });
    const a = ctxOf(w.timers);
    const b = ctxOf(w.timers);
    await w.timers.settle(() => Promise.all([c.load(a, 'getMany', 'p0001'), c.load(b, 'getMany', 'p0001'), c.call(a, 'list', { offset: 0, limit: 3 }), c.call(b, 'list', { limit: 3, offset: 0 })]));
    assert.equal(w.transport.stats.calls, 2);
    assert.equal(b.stats.keys.coalesced, 2);
  });

  it('serves from the shared cache within the TTL and calls again after it', async () => {
    const w = world();
    const c = make(w, 'pricing', { ...FULL, cacheTtlMs: { getMany: 1000 } });
    await w.timers.settle(() => c.load(ctxOf(w.timers), 'getMany', 'p0001'));
    await w.timers.run(500);
    const ctx = ctxOf(w.timers);
    await w.timers.settle(() => c.load(ctx, 'getMany', 'p0001'));
    assert.equal(ctx.stats.keys.shared_cache, 1);
    await w.timers.run(1100);
    await w.timers.settle(() => c.load(ctxOf(w.timers), 'getMany', 'p0001'));
    assert.equal(w.transport.stats.calls, 2);
  });

  it('a read-your-writes token newer than the cached version bypasses the cache', async () => {
    const w = world();
    const c = make(w, 'reviews', { ...FULL, cacheTtlMs: { summaries: 5000 } });
    await w.timers.settle(() => c.load(ctxOf(w.timers), 'summaries', 'p0001'));
    const ctx = ctxOf(w.timers, 1000, { minVersions: new Map([['reviews:p0001', 2]]) });
    await w.timers.settle(() => c.load(ctx, 'summaries', 'p0001'));
    assert.equal(ctx.stats.keys.fetched, 1);
    assert.equal(w.transport.stats.calls, 2);
  });
});

describe('ServiceClient deadlines, retries, contracts, limits', () => {
  it('a call slower than its deadline fails with a deadline error at the deadline', async () => {
    const w = world({ latency: { catalog: 500 } });
    const c = make(w, 'catalog');
    let failedAt = null;
    const err = await w.timers.settle(() => c.call(ctxOf(w.timers), 'list', { offset: 0, limit: 1 }).catch((e) => {
      failedAt = w.timers.now(); // here, not after settle(): the clock runs on to the last event
      return e;
    }));
    assert.equal(err.code, 'deadline');
    assert.equal(failedAt, 200);
  });

  it('retries a transient 503 once with jitter and succeeds', async () => {
    let n = 0;
    const w = world({ fault: () => (n++ === 0 ? 'unavailable' : null) });
    const registry = new Registry();
    const c = make(w, 'pricing', FULL, { metrics: bffMetrics(registry) });
    const ctx = ctxOf(w.timers);
    const p = await w.timers.settle(() => c.load(ctx, 'getMany', 'p0001'));
    assert.equal(p.productId, 'p0001');
    assert.equal(ctx.stats.retries, 1);
    assert.match(registry.render(), /bff_retries_total\{bff="bff",downstream="pricing",result="retried"\} 1/);
  });

  it('does not retry a timeout, a 404 or without retry options', async () => {
    const w = world({ fault: () => 'unavailable' });
    const c = make(w, 'pricing', { ...FULL, retry: null });
    const ctx = ctxOf(w.timers);
    const err = await w.timers.settle(() => c.load(ctx, 'getMany', 'p0001')).catch((e) => e);
    assert.equal(err.code, 'unavailable');
    assert.equal(ctx.stats.retries, 0);
    const w2 = world();
    const err2 = await w2.timers.settle(() => make(w2, 'reviews').call(ctxOf(w2.timers), 'list', { productId: 'p9999', limit: 1 })).catch((e) => e);
    assert.equal(err2.code, 'not_found');
  });

  it('an answer that breaks the consumer contract is a failed call', async () => {
    const w = world({ services: { pricing: { name: 'pricing', handle: () => ({ items: [{ productId: 'p0001', currency: 'USD', priceCents: 100, listCents: 100, version: 1 }] }) } } });
    const registry = new Registry();
    const c = make(w, 'pricing', FULL, { metrics: bffMetrics(registry) });
    const err = await w.timers.settle(() => c.load(ctxOf(w.timers), 'getMany', 'p0001')).catch((e) => e);
    assert.equal(err.code, 'contract');
    assert.match(err.message, /amountCents is missing/);
    assert.match(registry.render(), /bff_contract_violations_total\{bff="bff",downstream="pricing",op="getMany"\} 1/);
  });

  it('the concurrency limit refuses calls beyond maxInFlight + maxQueue at once', async () => {
    const w = world({ latency: { recommendations: 50 } });
    const c = make(w, 'recommendations', { ...FULL, coalescing: false, limiter: { maxInFlight: 2, maxQueue: 0 } });
    const results = await w.timers.settle(() => Promise.allSettled([1, 2, 3, 4].map((i) => c.call(ctxOf(w.timers), 'forUser', { userId: `u${i}`, limit: 2 }))));
    assert.deepEqual(results.map((r) => r.status), ['fulfilled', 'fulfilled', 'rejected', 'rejected']);
    assert.equal(results[2].reason.code, 'overloaded');
    assert.equal(w.transport.stats.calls, 2);
  });

  it('the breaker opens after repeated failures and then refuses without calling', async () => {
    const w = world({ fault: () => 'unavailable' });
    const c = make(w, 'recommendations', { ...FULL, coalescing: false, retry: null, breaker: { window: 10, minCalls: 5, failureRatio: 0.5, openMs: 2000 } });
    for (let i = 0; i < 5; i++) await w.timers.settle(() => c.call(ctxOf(w.timers), 'forUser', { userId: `u${i}`, limit: 2 })).catch(() => {});
    assert.equal(c.breaker.state, 'open');
    const err = await w.timers.settle(() => c.call(ctxOf(w.timers), 'forUser', { userId: 'x', limit: 2 })).catch((e) => e);
    assert.equal(err.code, 'circuit_open');
    assert.equal(w.transport.stats.calls, 5);
  });
});
