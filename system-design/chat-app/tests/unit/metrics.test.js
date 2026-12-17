/**
 * Unit tests for metrics and structured logging.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { ManualClock } from '../../src/clock.js';
import { createLogger, requestIdFrom } from '../../src/log.js';
import { Registry, percentile } from '../../src/metrics.js';

describe('metrics', () => {
  it('renders counters, gauges and histograms in Prometheus text format', () => {
    const r = new Registry();
    const c = r.counter('http_requests_total', 'Requests.');
    c.inc({ route: 'messages', status: '201' });
    c.inc({ route: 'messages', status: '201' }, 2);
    r.gauge('queue_depth', 'Depth.').set({}, 7);
    const h = r.histogram('latency_seconds', 'Latency.', { buckets: [0.01, 0.1] });
    h.observe({ route: 'messages' }, 0.005);
    h.observe({ route: 'messages' }, 0.05);
    h.observe({ route: 'messages' }, 5);
    const text = r.render();
    assert.match(text, /# TYPE http_requests_total counter\nhttp_requests_total\{route="messages",status="201"\} 3\n/);
    assert.match(text, /queue_depth 7\n/);
    assert.match(text, /latency_seconds_bucket\{route="messages",le="0.01"\} 1\n/);
    assert.match(text, /latency_seconds_bucket\{route="messages",le="0.1"\} 2\n/);
    assert.match(text, /latency_seconds_bucket\{route="messages",le="\+Inf"\} 3\n/);
    assert.match(text, /latency_seconds_count\{route="messages"\} 3\n/);
    assert.match(text, /latency_seconds_sum\{route="messages"\} 5.055\n/);
  });

  it('computes exact nearest-rank percentiles from recent samples', () => {
    const h = new Registry().histogram('x', 'x');
    for (let i = 1; i <= 100; i++) h.observe({}, i);
    assert.deepEqual(h.summary(), { count: 100, p50: 50, p95: 95, p99: 99 });
    assert.equal(percentile([], 99), 0);
    assert.equal(percentile([3, 1, 2], 50), 2);
  });

  it('keeps memory bounded with a ring of samples', () => {
    const h = new Registry().histogram('x', 'x', { maxSamples: 10 });
    for (let i = 0; i < 1000; i++) h.observe({}, i);
    const s = h.summary();
    assert.equal(s.count, 1000);
    assert.ok(s.p50 >= 990, 'only the most recent samples are kept');
  });

  it('escapes label values and rejects bad names and negative increments', () => {
    const r = new Registry();
    r.counter('c', 'c').inc({ path: 'a"b\\c\nd' });
    assert.match(r.render(), /c\{path="a\\"b\\\\c\\nd"\} 1/);
    assert.throws(() => r.counter('bad-name', 'x'), TypeError);
    assert.throws(() => r.counter('c', 'c').inc({}, -1), RangeError);
    assert.throws(() => r.gauge('c', 'c'), TypeError, 'one name, one type');
  });

  it('runs collectors before every render', () => {
    const r = new Registry();
    const g = r.gauge('size', 'size');
    let size = 1;
    r.onCollect(() => g.set({}, size));
    assert.match(r.render(), /size 1/);
    size = 5;
    assert.match(r.render(), /size 5/);
  });
});

describe('structured logs', () => {
  it('writes one JSON line per event with the request id', () => {
    const lines = [];
    const log = createLogger({ sink: (l) => lines.push(l), clock: new ManualClock(Date.UTC(2026, 0, 1)), base: { service: 's' } });
    log.child({ requestId: 'abc-1' }).info('request', { status: 201 });
    assert.deepEqual(JSON.parse(lines[0]), { ts: '2026-01-01T00:00:00.000Z', level: 'info', msg: 'request', service: 's', requestId: 'abc-1', status: 201 });
  });

  it('accepts a well-formed incoming request id and replaces a hostile one', () => {
    assert.equal(requestIdFrom('lb-7f3a.9', () => 'new'), 'lb-7f3a.9');
    assert.equal(requestIdFrom('bad id\n{"level":"error"}', () => 'new'), 'new');
    assert.equal(requestIdFrom('x'.repeat(200), () => 'new'), 'new');
    assert.equal(requestIdFrom(undefined, () => 'new'), 'new');
  });
});
