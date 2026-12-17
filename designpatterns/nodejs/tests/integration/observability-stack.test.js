// Integration: correlation id + trace context + log aggregation across three
// in-process services. One checkout request goes gateway -> orders -> payments;
// every service is wrapped by the correlation middleware, opens a span from the
// incoming traceparent and logs through its request context into one
// aggregator. The logs are then queried by correlation id and by trace id, and
// the rebuilt trace tree must match the call graph.
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { CORRELATION_HEADER, CorrelationMiddleware } from '../../microservices/correlationid/correlation-id.js';
import {
  SequentialIdGenerator, SpanCollector, Tracer, buildTrace, inject,
} from '../../microservices/distributedtracing/distributed-tracing.js';
import { Aggregator } from '../../microservices/logaggregation/log-aggregation.js';

/** Three wrapped services sharing one clock, one collector and one aggregator. */
function shop({ paymentDeclined = false } = {}) {
  const clock = { now: 1000 };
  const now = () => clock.now;
  const collector = new SpanCollector();
  const logs = new Aggregator();
  const ids = new SequentialIdGenerator();
  let cid = 0;
  const idGenerator = () => `cid-${++cid}`;
  const tracer = (service) => new Tracer({ service, clock: now, ids, collector });
  const middleware = (service, logFormat) =>
    new CorrelationMiddleware({ service, idGenerator, clock: now, sink: (s, line) => logs.ingest(s, line), logFormat });
  const [payTracer, orderTracer, gwTracer] = [tracer('payments'), tracer('orders'), tracer('gateway')];

  const payments = middleware('payments', 'json').wrap((request, ctx) => {
    const span = payTracer.startSpanFromHeaders('POST /payments', request.headers);
    clock.now += 30;
    try {
      if (paymentDeclined) {
        span.setStatus('ERROR');
        ctx.log('ERROR', 'card declined', { trace_id: span.traceId });
        return { status: 402, body: 'declined' };
      }
      span.setStatus('OK');
      ctx.log('INFO', 'payment captured', { trace_id: span.traceId, amount_cents: '1999' });
      return { status: 200, body: 'paid' };
    } finally {
      span.end();
    }
  });

  const orders = middleware('orders', 'kv').wrap(async (request, ctx) => {
    const span = orderTracer.startSpanFromHeaders('POST /orders', request.headers);
    clock.now += 5;
    ctx.log('INFO', 'creating order', { trace_id: span.traceId, order_id: '42' });
    const paid = await ctx.call(payments, { method: 'POST', path: '/payments', headers: inject(span.context(), {}) });
    clock.now += 2;
    if (paid.status !== 200) ctx.log('WARN', 'order cancelled', { trace_id: span.traceId, order_id: '42' });
    span.end();
    return { status: paid.status === 200 ? 201 : 409 };
  });

  const gateway = middleware('gateway', 'json').wrap(async (request, ctx) => {
    const span = gwTracer.startSpanFromHeaders('GET /checkout', request.headers);
    ctx.log('INFO', 'request received', { trace_id: span.traceId, path: request.path });
    clock.now += 1;
    const response = await ctx.call(orders, { method: 'POST', path: '/orders', headers: inject(span.context(), {}) });
    clock.now += 1;
    ctx.log('INFO', 'request completed', { trace_id: span.traceId, status: String(response.status) });
    span.end();
    return { status: response.status };
  });

  return { gateway, collector, logs };
}

const lines = (records) => records.map((r) => `${r.timestampMs} ${r.service} ${r.level} ${r.message}`);

test('one id and one trace follow the request through three services', async () => {
  const { gateway, collector, logs } = shop();
  const response = await gateway({ method: 'GET', path: '/checkout' });
  assert.equal(response.status, 201);
  const cid = response.headers[CORRELATION_HEADER];
  assert.equal(cid, 'cid-1'); // generated once at the edge, reused downstream

  const byCid = logs.query({ fields: { correlation_id: cid } });
  assert.deepEqual(lines(byCid), [
    '1000 gateway INFO request received',
    '1006 orders INFO creating order',
    '1036 payments INFO payment captured',
    '1039 gateway INFO request completed',
  ]);
  assert.equal(logs.droppedCount(), 0);

  // The logs carry the trace id too, so logs and traces can be joined.
  const [traceId] = collector.traceIds();
  assert.deepEqual(logs.query({ fields: { trace_id: traceId } }), byCid);

  const tree = buildTrace(collector.trace(traceId));
  assert.deepEqual(tree.render(), [
    'gateway:GET /checkout 39ms',
    '  orders:POST /orders 37ms',
    '    payments:POST /payments 30ms',
  ]);
  assert.deepEqual(tree.criticalPath().map((n) => n.span.service), ['gateway', 'orders', 'payments']);
});

test('client-supplied ids are continued and two requests stay separate', async () => {
  const { gateway, collector, logs } = shop();
  const clientTrace = '4bf92f3577b34da6a3ce929d0e0e4736';
  await gateway({
    method: 'GET', path: '/checkout',
    headers: { 'x-correlation-id': 'client-7', traceparent: `00-${clientTrace}-00f067aa0ba902b7-01` },
  });
  await gateway({ method: 'GET', path: '/checkout' });

  assert.deepEqual(collector.traceIds(), [clientTrace, `${'0'.repeat(31)}1`]);
  const tree = buildTrace(collector.trace(clientTrace));
  assert.equal(tree.roots()[0].span.parentId, '00f067aa0ba902b7'); // the client's span, not collected here
  assert.equal(logs.query({ fields: { correlation_id: 'client-7' } }).length, 4);
  assert.equal(logs.query({ fields: { correlation_id: 'cid-1' } }).length, 4);
});

test('a declined payment is found by level and marked in the trace', async () => {
  const { gateway, collector, logs } = shop({ paymentDeclined: true });
  const response = await gateway({ method: 'GET', path: '/checkout', headers: { [CORRELATION_HEADER]: 'bad id with spaces' } });
  assert.equal(response.status, 409);
  const cid = response.headers[CORRELATION_HEADER];
  assert.deepEqual(lines(logs.query({ fields: { correlation_id: cid }, minLevel: 'WARN' })), [
    '1000 gateway WARN invalid correlation id replaced',
    '1036 payments ERROR card declined',
    '1038 orders WARN order cancelled',
  ]);
  const counts = logs.countByLevel({ fields: { correlation_id: cid } });
  assert.equal(counts.ERROR, 1);
  assert.equal(counts.WARN, 2);
  const [traceId] = collector.traceIds();
  assert.equal(buildTrace(collector.trace(traceId)).render().at(-1), '    payments:POST /payments 30ms ERROR');
});
