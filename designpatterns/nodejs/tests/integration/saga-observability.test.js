// Integration: an order saga that is traced, correlated and logged. The orders
// service is wrapped by the correlation middleware and runs the saga lesson's
// orchestrator. Every step and compensation gets a child span of the request
// span and a log line with the correlation id, so a failed saga can be
// investigated from either side: the aggregated logs or the trace tree.
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { CORRELATION_HEADER, CorrelationMiddleware } from '../../microservices/correlationid/correlation-id.js';
import { SequentialIdGenerator, SpanCollector, Tracer, buildTrace } from '../../microservices/distributedtracing/distributed-tracing.js';
import { Aggregator } from '../../microservices/logaggregation/log-aggregation.js';
import { Saga, SagaStatus } from '../../microservices/saga/saga.js';

test('a failed saga shows its compensation in the logs and in the trace', async () => {
  const clock = { now: 0 };
  const collector = new SpanCollector();
  const logs = new Aggregator();
  const tracer = new Tracer({ service: 'orders', clock: () => clock.now, ids: new SequentialIdGenerator(), collector });
  const stock = { book: 5 };

  const placeOrder = async (request, ctx) => {
    const root = tracer.startSpanFromHeaders('place_order', request.headers);
    // Wraps one saga action in a child span plus a log line.
    const traced = (name, work) => () => {
      const span = tracer.startSpan(name, root.context());
      clock.now += 10;
      try {
        work();
      } catch (error) {
        span.setStatus('ERROR');
        ctx.log('ERROR', `${name} failed`, { reason: error.message });
        throw error;
      } finally {
        span.end();
      }
      ctx.log('INFO', `${name} done`);
    };
    const result = await new Saga([
      {
        name: 'reserve_stock',
        action: traced('reserve_stock', () => { stock.book -= 1; }),
        compensate: traced('undo reserve_stock', () => { stock.book += 1; }),
      },
      {
        name: 'charge_card',
        action: traced('charge_card', () => { throw new Error('card declined'); }),
        compensate: () => {},
      },
    ]).run({});
    root.setStatus(result.status === SagaStatus.COMPLETED ? 'OK' : 'ERROR');
    ctx.log(result.error ? 'WARN' : 'INFO', `saga ${result.status}`, { log: result.log.join(',') });
    root.end();
    return { status: result.error ? 409 : 201 };
  };

  const service = new CorrelationMiddleware({
    service: 'orders', idGenerator: () => 'cid-1', clock: () => clock.now, sink: (s, line) => logs.ingest(s, line),
  }).wrap(placeOrder);
  const response = await service({ method: 'POST', path: '/orders', headers: { [CORRELATION_HEADER]: 'order-req-9' } });

  assert.equal(response.status, 409);
  assert.deepEqual(stock, { book: 5 });
  assert.deepEqual(logs.query({ fields: { correlation_id: 'order-req-9' } }).map((r) => r.message), [
    'reserve_stock done', 'charge_card failed', 'undo reserve_stock done', 'saga COMPENSATED',
  ]);
  const [failure] = logs.query({ minLevel: 'ERROR' });
  assert.equal(failure.fields.reason, 'card declined');
  assert.equal(logs.query({ minLevel: 'WARN' }).at(-1).fields.log, 'do:reserve_stock,fail:charge_card,undo:reserve_stock');

  const [traceId] = collector.traceIds();
  assert.deepEqual(buildTrace(collector.trace(traceId)).render(), [
    'orders:place_order 30ms ERROR',
    '  orders:reserve_stock 10ms',
    '  orders:charge_card 10ms ERROR',
    '  orders:undo reserve_stock 10ms',
  ]);
});
