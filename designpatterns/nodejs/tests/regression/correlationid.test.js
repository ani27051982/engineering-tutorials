// Regression: fixtures/regression/correlationid.json
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { loadFixture } from '../helpers/fixtures.js';
import {
  CORRELATION_HEADER, CorrelationMiddleware, isValidCorrelationId, sequentialIds,
} from '../../microservices/correlationid/correlation-id.js';

const fixture = loadFixture('correlationid');

for (const c of fixture.validation) {
  test(`correlationid validation: ${c.name}`, () => {
    assert.equal(isValidCorrelationId(c.value), c.expected);
  });
}

/** gateway (JSON logs) -> orders (key=value) -> payments (key=value), as the contract describes. */
function checkoutChain(logs) {
  const sink = (service, line) => logs.push(`${service}|${line}`);
  const clock = () => 1000;
  const payments = new CorrelationMiddleware({ service: 'payments', idGenerator: sequentialIds('pay-'), clock, sink })
    .wrap((request, ctx) => {
      ctx.log('INFO', 'payment captured', { amount_cents: '1999' });
      return { status: 200, body: 'paid' };
    });
  const orders = new CorrelationMiddleware({ service: 'orders', idGenerator: sequentialIds('ord-'), clock, sink })
    .wrap(async (request, ctx) => {
      ctx.log('INFO', 'creating order', { order_id: '42' });
      await ctx.call(payments, { method: 'POST', path: '/payments' });
      return { status: 201, body: 'order 42' };
    });
  return new CorrelationMiddleware({ service: 'gateway', idGenerator: sequentialIds('gw-'), clock, sink, logFormat: 'json' })
    .wrap(async (request, ctx) => {
      ctx.log('INFO', 'request received', { path: request.path });
      const response = await ctx.call(orders, { method: 'POST', path: '/orders' });
      ctx.log('INFO', 'request completed', { status: String(response.status) });
      return { status: response.status, body: response.body };
    });
}

for (const c of fixture.requests) {
  test(`correlationid request: ${c.name}`, async () => {
    const logs = [];
    const response = await checkoutChain(logs)({ method: 'GET', path: '/checkout', headers: { ...c.headers } });
    assert.deepEqual(
      { response_header: response.headers[CORRELATION_HEADER], status: response.status, logs },
      c.expected,
    );
  });
}
