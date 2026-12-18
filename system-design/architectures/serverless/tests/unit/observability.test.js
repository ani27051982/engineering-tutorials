/**
 * Metrics, logs and determinism of the worked examples.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { createApp } from '../../src/app.js';
import { mulberry32, SimClock } from '../../src/clock.js';
import { createLogger, idFrom, isSafeId, LogStore } from '../../src/log.js';
import { percentile, Registry } from '../../src/metrics.js';
import { attachApp, createMetrics } from '../../src/observability.js';
import { metricSum } from '../../scripts/http-load.js';
import { concurrencyScenario, coldStartScenario, partitionsScenario } from '../../scripts/scenarios.js';

describe('metrics', () => {
  it('exposes platform, queue, database and payment metrics in Prometheus text', () => {
    const clock = new SimClock();
    const registry = new Registry();
    const m = createMetrics(registry);
    const app = createApp({ clock, profile: 'sim', onReport: m.onReport });
    attachApp(registry, m, app);
    for (let i = 0; i < 3; i++) app.platform.invoke('get-product', { productId: 'p-0001' });
    app.platform.invoke('create-order', { orderId: 'ord-1', customerId: 'c', items: [{ sku: 'p-0001', qty: 1 }] });
    clock.run(60_000);
    const text = registry.render();
    assert.equal(metricSum(text, 'function_invocations_total', { function: 'get-product', outcome: 'ok' }), 3);
    assert.equal(metricSum(text, 'function_cold_starts_total', { function: 'get-product' }), 3);
    assert.equal(metricSum(text, 'payments_charges_total'), 1);
    assert.equal(metricSum(text, 'queue_messages_sent_total', { queue: 'payments' }), 1);
    assert.equal(metricSum(text, 'function_init_duration_seconds_count', { function: 'get-product' }), 3);
    assert.match(text, /# TYPE function_latency_seconds histogram/);
    assert.match(text, /account_concurrency_limit 1000/);
    app.stop();
  });

  it('computes nearest-rank percentiles', () => {
    const xs = Array.from({ length: 100 }, (_, i) => i + 1);
    assert.equal(percentile(xs, 50), 50);
    assert.equal(percentile(xs, 99), 99);
    assert.equal(percentile([], 99), 0);
  });
});

describe('logs', () => {
  it('writes JSON lines and finds every line of a request id', () => {
    const store = new LogStore({ max: 10 });
    const log = createLogger({ sink: store.sink, clock: new SimClock(Date.UTC(2026, 0, 1)) });
    log.info('REPORT', { requestId: 'r-1', durationMs: 5 });
    log.info('REPORT', { requestId: 'r-2' });
    log.warn('THROTTLED', { requestId: 'r-1' });
    const lines = store.find('r-1');
    assert.deepEqual(lines.map((l) => l.msg), ['REPORT', 'THROTTLED']);
    assert.equal(lines[0].ts, '2026-01-01T00:00:00.000Z');
  });

  it('accepts a safe X-Request-Id and replaces an unsafe one', () => {
    assert.equal(idFrom('abc-123', () => 'new'), 'abc-123');
    assert.equal(idFrom('bad id\n', () => 'new'), 'new');
    assert.equal(isSafeId('a'.repeat(200)), false);
  });
});

describe('determinism', () => {
  it('gives the same worked examples on every run', () => {
    for (const fn of [coldStartScenario, concurrencyScenario, partitionsScenario]) assert.deepEqual(fn(), fn());
  });

  it('seeds every random choice', () => {
    const a = mulberry32(9);
    const b = mulberry32(9);
    for (let i = 0; i < 100; i++) assert.equal(a(), b());
  });
});
