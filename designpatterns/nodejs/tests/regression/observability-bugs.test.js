// Regression: named tests for bugs in the observability lessons (distributed
// tracing, log aggregation, correlation id). Each test name says which bug it
// guards against.
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import {
  SequentialIdGenerator, SpanCollector, Tracer, parseTraceparent,
} from '../../microservices/distributedtracing/distributed-tracing.js';
import { Aggregator } from '../../microservices/logaggregation/log-aggregation.js';
import {
  CORRELATION_HEADER, CorrelationMiddleware, sequentialIds,
} from '../../microservices/correlationid/correlation-id.js';

const tracer = () => new Tracer({ service: 's', clock: () => 0, ids: new SequentialIdGenerator(), collector: new SpanCollector() });

test('bug: an all-zero trace id in traceparent was accepted and glued unrelated requests into one trace', () => {
  const header = `00-${'0'.repeat(32)}-00f067aa0ba902b7-01`;
  assert.equal(parseTraceparent(header), null);
  const span = tracer().startSpanFromHeaders('x', { traceparent: header });
  assert.equal(span.parentId, null);
  assert.notEqual(span.traceId, '0'.repeat(32));
});

test('bug: a child span drew a fresh trace id and split one request into many traces', () => {
  const t = tracer();
  const root = t.startSpan('root');
  const grandchild = t.startSpan('b', t.startSpan('a', root.context()).context());
  assert.equal(grandchild.traceId, root.traceId);
});

test('bug: a JSON integer above 2^53 was silently rounded instead of being dropped or kept exact', () => {
  const agg = new Aggregator();
  assert.equal(agg.ingest('orders', '{"ts":1,"level":"INFO","msg":"x","id":9007199254740993}'), true);
  assert.equal(agg.records()[0].fields.id, '9007199254740993');
});

test('bug: query results with equal timestamps were reordered instead of keeping arrival order', () => {
  const agg = new Aggregator();
  for (const [service, msg] of [['zeta', 'first'], ['alpha', 'second'], ['mid', 'third']]) {
    agg.ingest(service, `ts=5 level=INFO msg=${msg}`);
  }
  assert.deepEqual(agg.query().map((r) => r.message), ['first', 'second', 'third']);
});

test('bug: one malformed line threw out of ingest and stopped the pipeline instead of being counted', () => {
  const agg = new Aggregator();
  assert.equal(agg.ingest('orders', '{"ts":1,"level":"INFO","msg":"x"'), false);
  assert.equal(agg.ingest('orders', 'ts=2 level=INFO msg=y'), true);
  assert.equal(agg.droppedCount(), 1);
});

test('bug: an invalid incoming correlation id was echoed, letting CR/LF forge headers and log lines', async () => {
  const lines = [];
  const handler = new CorrelationMiddleware({
    service: 'gw', idGenerator: sequentialIds('gw-'), clock: () => 0, sink: (s, line) => lines.push(line),
  }).wrap(() => ({ status: 200 }));
  const response = await handler({ method: 'GET', path: '/', headers: { [CORRELATION_HEADER]: 'x\r\nSet-Cookie: admin=1' } });
  assert.equal(response.headers[CORRELATION_HEADER], 'gw-1');
  assert.ok(lines.every((line) => !line.includes('Set-Cookie')));
});

test('bug: the downstream service generated its own id because the caller did not forward the header', async () => {
  const seen = [];
  const noSink = () => {};
  const pay = new CorrelationMiddleware({ service: 'pay', idGenerator: sequentialIds('pay-'), clock: () => 0, sink: noSink })
    .wrap((request, ctx) => {
      seen.push(ctx.correlationId);
      return { status: 200 };
    });
  const orders = new CorrelationMiddleware({ service: 'orders', idGenerator: sequentialIds('ord-'), clock: () => 0, sink: noSink })
    .wrap((request, ctx) => ctx.call(pay, { method: 'POST', path: '/pay' }));
  await orders({ method: 'GET', path: '/', headers: { [CORRELATION_HEADER]: 'abc' } });
  assert.deepEqual(seen, ['abc']);
});

test('bug: only \\n was escaped, so a CR, a terminal escape or U+2028 forged or garbled a key=value line', async () => {
  const lines = [];
  const handler = new CorrelationMiddleware({
    service: 'gw', idGenerator: sequentialIds('gw-'), clock: () => 0, sink: (s, line) => lines.push(line),
  }).wrap((request, ctx) => {
    ctx.log('INFO', 'ok\rts=1', { agent: '\x1b[2K\u2028\t', path: '/a\r\n"\\' });
    return { status: 200 };
  });
  await handler({ method: 'GET', path: '/', headers: {} });
  assert.deepEqual(lines, [
    'ts=0 level=INFO msg="ok\\rts=1" agent="\\u001b[2K\\u2028\t" correlation_id=gw-1 path="/a\\r\\n\\"\\\\"',
  ]);
});
