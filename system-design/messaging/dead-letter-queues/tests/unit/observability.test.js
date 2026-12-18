/**
 * Metrics, structured logs with the request id, and percentiles.
 *
 * Author: Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { createLogger, idFrom, MemorySink } from '../../src/log.js';
import { percentile, Registry } from '../../src/metrics.js';
import { attachPipeline, createMetrics } from '../../src/observability.js';
import { RedriveJob } from '../../src/redrive.js';
import { metricSum } from '../../scripts/http-load.js';
import { placeOrder, S, world } from '../helpers.js';

describe('metrics', () => {
  it('percentiles are exact on the samples', () => {
    const xs = Array.from({ length: 100 }, (_, i) => i + 1);
    assert.equal(percentile(xs, 50), 50);
    assert.equal(percentile(xs, 99), 99);
    assert.equal(percentile([], 50), 0);
  });

  it('GET /metrics carries DLQ depth, oldest age, redrive rate, lag, breaker state and the latency histogram', () => {
    const w = world({ storm: { pause: true } });
    const registry = new Registry();
    const m = createMetrics(registry);
    attachPipeline(registry, m, w.p);
    for (let i = 0; i < 40; i++) placeOrder(w, `ord-${i}`, { poison: i % 4 === 0, at: i * 10 });
    w.run(30 * S);
    let text = registry.render();
    assert.equal(metricSum(text, 'dlq_depth'), 10);
    assert.equal(metricSum(text, 'dlq_depth_by_kind', { kind: 'poison' }), 10);
    assert.ok(metricSum(text, 'dlq_oldest_message_age_seconds') >= 29);
    assert.equal(metricSum(text, 'dlq_dead_lettered_total', { kind: 'poison', error_class: 'SchemaError' }), 10);
    assert.equal(metricSum(text, 'parked_messages'), 20);
    assert.equal(metricSum(text, 'held_keys'), 10);
    assert.equal(metricSum(text, 'messages_terminal_total', { outcome: 'done' }), 90);
    assert.equal(metricSum(text, 'messages_published_total', { topic: 'orders' }), 120);
    assert.equal(metricSum(text, 'breaker_state', { breaker: 'storm' }), 0);
    assert.equal(metricSum(text, 'consumer_lag_messages'), 0);
    assert.match(text, /message_end_to_end_seconds_bucket\{outcome="done",le="0.025"\}/);
    assert.equal(m.e2e.summary({ outcome: 'done' }).count, 90);

    new RedriveJob({ pipeline: w.p, fix: 'rename-qty-to-quantity', ratePerSec: 2 }).start();
    w.run(2_500);
    text = registry.render();
    assert.equal(metricSum(text, 'redrive_jobs_running'), 1);
    assert.equal(metricSum(text, 'redrive_rate_limit_per_second'), 2);
    assert.equal(metricSum(text, 'redrive_replayed_total'), 6);
    assert.equal(metricSum(text, 'redrive_replays_per_second'), 0.6, '6 replays in the last 10 s');
    w.run(10 * S);
    text = registry.render();
    assert.equal(metricSum(text, 'dlq_depth'), 0);
    assert.equal(metricSum(text, 'redrive_succeeded_total'), 10);
    assert.equal(metricSum(text, 'parked_messages'), 0);
  });

  it('label values come from fixed sets, never from ids', () => {
    const w = world();
    const registry = new Registry();
    attachPipeline(registry, createMetrics(registry), w.p);
    for (let i = 0; i < 50; i++) placeOrder(w, `ord-${i}`, { poison: true, at: i });
    w.run(5 * S);
    const text = registry.render();
    assert.doesNotMatch(text, /ord-|msg-|dlq-0/);
  });
});

describe('structured logs', () => {
  it('accepts a well-formed request id and replaces anything else', () => {
    assert.equal(idFrom('req-1:a.b_c'), 'req-1:a.b_c');
    assert.equal(idFrom('bad id\nINJECTED', () => 'new'), 'new');
    assert.equal(idFrom('x'.repeat(65), () => 'new'), 'new');
  });

  it('one request id follows a message from the POST to the dead letter to the replay', () => {
    const sink = new MemorySink();
    const w = world({ logger: createLogger({ sink: sink.sink, clock: { now: () => 0 } }) });
    const ev = { orderId: 'ord-1', type: 'OrderCreated', seq: 1, warehouse: 'w-0', items: [{ sku: 'a', qty: 1 }] };
    w.p.publish(ev, { requestId: 'req-trace-1' });
    w.run(5 * S);
    new RedriveJob({ pipeline: w.p, fix: 'rename-qty-to-quantity', ratePerSec: Infinity }).start();
    w.run(5 * S);
    const lines = sink.parsed().filter((l) => l.requestId === 'req-trace-1');
    assert.deepEqual(lines.map((l) => l.msg), ['dead-lettered', 'succeeded']);
    assert.equal(lines[0].kind, 'poison');
    assert.equal(lines[0].dlqId, 'dlq-000001');
    assert.equal(lines[1].where, 'redrive');
    for (const l of lines) assert.ok(l.ts && l.level && l.messageId === 'msg-000001' && l.key === 'ord-1');
  });
});
