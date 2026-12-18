/**
 * The metrics library, the logger and request ids.
 *
 * Author: Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { createLogger, idFrom, MemorySink } from '../../src/log.js';
import { percentile, Registry } from '../../src/metrics.js';
import { createMetrics } from '../../src/observability.js';

describe('metrics', () => {
  it('percentile is nearest-rank', () => {
    const xs = Array.from({ length: 100 }, (_, i) => i + 1);
    assert.equal(percentile(xs, 50), 50);
    assert.equal(percentile(xs, 99), 99);
    assert.equal(percentile([], 99), 0);
  });

  it('renders counters, gauges and histograms in the Prometheus text format', () => {
    const reg = new Registry();
    const m = createMetrics(reg);
    m.requests.inc({ route: 'cart_get', status: '200' });
    m.lookups.sync({ result: 'miss' }, 3);
    m.ready.set({}, 1);
    m.latency.observe({ route: 'cart_get' }, 0.002);
    m.latency.observe({ route: 'cart_get' }, 0.2);
    const text = reg.render();
    assert.match(text, /^# TYPE http_requests_total counter$/m);
    assert.match(text, /^http_requests_total\{route="cart_get",status="200"\} 1$/m);
    assert.match(text, /^session_lookups_total\{result="miss"\} 3$/m);
    assert.match(text, /^ready 1$/m);
    assert.match(text, /^http_request_duration_seconds_bucket\{route="cart_get",le="0.0025"\} 1$/m);
    assert.match(text, /^http_request_duration_seconds_count\{route="cart_get"\} 2$/m);
    const s = m.latency.summary({ route: 'cart_get' });
    assert.equal(s.count, 2);
    assert.equal(s.p99, 0.2);
    assert.throws(() => m.requests.inc({}, -1));
  });
});

describe('logs and request ids', () => {
  it('one JSON object per line, child loggers add fields', () => {
    const sink = new MemorySink();
    const log = createLogger({ sink: sink.sink, clock: { now: () => 0 }, base: { service: 'shop' } }).child({ instance: 'i-2' });
    log.info('request', { requestId: 'r-1', status: 200 });
    const [line] = sink.parsed();
    assert.deepEqual(line, { ts: '1970-01-01T00:00:00.000Z', level: 'info', msg: 'request', service: 'shop', instance: 'i-2', requestId: 'r-1', status: 200 });
  });

  it('keeps a well-formed request id and replaces one that could break a log line', () => {
    assert.equal(idFrom('abc-123'), 'abc-123');
    assert.equal(idFrom('bad id\n{"x":1}', () => 'fresh'), 'fresh');
    assert.equal(idFrom(undefined, () => 'fresh'), 'fresh');
  });
});
