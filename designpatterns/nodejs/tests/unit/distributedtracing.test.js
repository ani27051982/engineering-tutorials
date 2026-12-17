// Unit tests: microservices/distributedtracing
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import {
  SequentialIdGenerator, SpanCollector, SpanEndedError, SpanStatus, TraceError, Tracer,
  buildTrace, extract, formatTraceparent, inject, parseTraceparent, spanData,
} from '../../microservices/distributedtracing/distributed-tracing.js';

const TRACE = '4bf92f3577b34da6a3ce929d0e0e4736';
const SPAN = '00f067aa0ba902b7';

function world() {
  const clock = { now: 0 };
  const collector = new SpanCollector();
  const tracer = new Tracer({ service: 'gateway', clock: () => clock.now, ids: new SequentialIdGenerator(), collector });
  return { clock, collector, tracer };
}

test('sequential ids have W3C lengths and start at one', () => {
  const ids = new SequentialIdGenerator();
  assert.equal(ids.nextTraceId(), `${'0'.repeat(31)}1`);
  assert.equal(ids.nextSpanId(), `${'0'.repeat(15)}1`);
  assert.equal(ids.nextSpanId(), `${'0'.repeat(15)}2`);
  assert.equal(ids.nextTraceId(), `${'0'.repeat(31)}2`);
});

test('root span starts a new sampled trace', () => {
  const { clock, tracer } = world();
  clock.now = 10;
  const span = tracer.startSpan('GET /checkout');
  assert.equal(span.parentId, null);
  assert.deepEqual(span.context(), { traceId: `${'0'.repeat(31)}1`, spanId: `${'0'.repeat(15)}1`, sampled: true });
  assert.equal(span.startMs, 10);
  assert.equal(span.status, SpanStatus.UNSET);
});

test('child span joins the parent trace', () => {
  const { tracer } = world();
  const root = tracer.startSpan('root');
  const child = tracer.startSpan('child', root.context());
  assert.equal(child.traceId, root.traceId);
  assert.equal(child.parentId, root.spanId);
});

test('end exports an immutable copy with duration', () => {
  const { clock, collector, tracer } = world();
  const span = tracer.startSpan('POST /orders');
  span.setAttribute('order_id', '42');
  span.setAttribute('order_id', '43');
  span.setStatus('OK');
  clock.now += 25;
  const data = span.end();
  assert.deepEqual(collector.spans(), [data]);
  assert.equal(data.endMs - data.startMs, 25);
  assert.deepEqual(data.attributes, { order_id: '43' });
  assert.ok(Object.isFrozen(data));
});

test('ended span rejects changes and a second end', () => {
  const { collector, tracer } = world();
  const span = tracer.startSpan('x');
  span.end();
  assert.throws(() => span.end(), SpanEndedError);
  assert.throws(() => span.setAttribute('k', 'v'), SpanEndedError);
  assert.throws(() => span.setStatus('ERROR'), SpanEndedError);
  assert.equal(collector.spans().length, 1);
});

test('unknown status is rejected', () => {
  assert.throws(() => world().tracer.startSpan('x').setStatus('BROKEN'), RangeError);
});

test('unsampled span propagates but is not exported', () => {
  const { collector, tracer } = world();
  const span = tracer.startSpan('x', { traceId: TRACE, spanId: SPAN, sampled: false });
  const child = tracer.startSpan('y', span.context());
  assert.equal(child.context().sampled, false);
  child.end();
  span.end();
  assert.deepEqual(collector.spans(), []);
});

test('parse keeps only the sampled bit and round-trips', () => {
  assert.deepEqual(parseTraceparent(`00-${TRACE}-${SPAN}-00`), { traceId: TRACE, spanId: SPAN, sampled: false });
  assert.equal(formatTraceparent(parseTraceparent(`00-${TRACE}-${SPAN}-03`)), `00-${TRACE}-${SPAN}-01`);
});

for (const bad of [`00-${TRACE.toUpperCase()}-${SPAN}-01`, `00-${'0'.repeat(32)}-${SPAN}-01`, `00-${TRACE}-${'0'.repeat(16)}-01`,
  `01-${TRACE}-${SPAN}-01`, `00-${TRACE}-${SPAN}-0g`, `00-${TRACE}-${SPAN}-01 `, '', undefined]) {
  test(`invalid traceparent is rejected: ${JSON.stringify(bad)}`, () => {
    assert.equal(parseTraceparent(bad), null);
  });
}

test('inject replaces other-cased header and extract ignores case', () => {
  const headers = { TraceParent: 'stale', accept: 'json' };
  inject({ traceId: TRACE, spanId: SPAN, sampled: true }, headers);
  assert.deepEqual(headers, { accept: 'json', traceparent: `00-${TRACE}-${SPAN}-01` });
  assert.deepEqual(extract({ TRACEPARENT: `00-${TRACE}-${SPAN}-01` }), { traceId: TRACE, spanId: SPAN, sampled: true });
  assert.equal(extract({}), null);
});

test('startSpanFromHeaders continues or restarts', () => {
  const { tracer } = world();
  const joined = tracer.startSpanFromHeaders('a', { traceparent: `00-${TRACE}-${SPAN}-01` });
  assert.equal(joined.traceId, TRACE);
  assert.equal(joined.parentId, SPAN);
  const fresh = tracer.startSpanFromHeaders('b', { traceparent: 'garbage' });
  assert.equal(fresh.parentId, null);
});

const data = (spanId, parentId, name, startMs, endMs, traceId = TRACE) =>
  spanData({ traceId, spanId, parentId, name, service: 'svc', startMs, endMs });

test('buildTrace nests children in start order with the critical path', () => {
  const tree = buildTrace([data('c', 'a', 'late', 5, 9), data('a', null, 'root', 0, 10), data('b', 'a', 'early', 1, 3)]);
  assert.deepEqual(tree.render(), ['svc:root 10ms', '  svc:early 2ms', '  svc:late 4ms']);
  assert.deepEqual(tree.criticalPath().map((n) => n.span.name), ['root', 'late']);
  assert.equal(tree.roots()[0].durationMs, 10);
});

test('orphan becomes an extra root and errors are rendered', () => {
  const tree = buildTrace([data('b', 'missing', 'orphan', 2, 3),
    spanData({ traceId: TRACE, spanId: 'a', parentId: null, name: 'pay', service: 'payments', startMs: 0, endMs: 4, status: 'ERROR' })]);
  assert.deepEqual(tree.render(), ['payments:pay 4ms ERROR', 'svc:orphan 1ms']);
});

test('buildTrace rejects bad input', () => {
  assert.throws(() => buildTrace([]), TraceError);
  assert.throws(() => buildTrace([data('a', null, 'x', 0, 1), data('a', null, 'y', 0, 1)]), TraceError);
  assert.throws(() => buildTrace([data('a', null, 'x', 0, 1), data('b', null, 'y', 0, 1, 'f'.repeat(32))]), TraceError);
  assert.throws(() => buildTrace([data('a', null, 'x', 0, 9), data('b', 'c', 'y', 1, 2), data('c', 'b', 'z', 1, 2)]), TraceError);
});

test('collector groups by trace in first-seen order', () => {
  const { collector, tracer } = world();
  const first = tracer.startSpan('one');
  const second = tracer.startSpan('two');
  second.end();
  first.end();
  assert.deepEqual(collector.traceIds(), [second.traceId, first.traceId]);
  assert.deepEqual(collector.trace(first.traceId).map((s) => s.name), ['one']);
});
