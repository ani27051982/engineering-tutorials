// Unit tests: microservices/correlationid
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import {
  CORRELATION_HEADER, CorrelationMiddleware, isValidCorrelationId, sequentialIds,
} from '../../microservices/correlationid/correlation-id.js';

test('validation', () => {
  for (const ok of ['abc', 'a'.repeat(64), 'A.b_c-9']) assert.equal(isValidCorrelationId(ok), true, ok);
  for (const bad of ['', 'a'.repeat(65), 'a b', 'a\nb', 'café', undefined, null, 42]) {
    assert.equal(isValidCorrelationId(bad), false, String(bad));
  }
});

test('sequential ids', () => {
  const ids = sequentialIds('cid-');
  assert.deepEqual([ids(), ids()], ['cid-1', 'cid-2']);
});

function fixture(logFormat = 'kv') {
  const lines = [];
  const seen = [];
  const middleware = new CorrelationMiddleware({
    service: 'orders', idGenerator: sequentialIds('ord-'), clock: () => 7, sink: (s, l) => lines.push([s, l]), logFormat,
  });
  const handler = (request, ctx) => {
    seen.push(ctx);
    ctx.log('info', 'handled', { path: request.path });
    return { status: 200, headers: { 'x-correlation-id': 'handler-tried-to-change-it' }, body: 'ok' };
  };
  return { lines, seen, service: middleware.wrap(handler), middleware };
}

test('missing header gets a generated id echoed in the response', async () => {
  const f = fixture();
  const response = await f.service({ method: 'GET', path: '/orders' });
  assert.deepEqual(response.headers, { [CORRELATION_HEADER]: 'ord-1' });
  assert.deepEqual(f.lines, [['orders', 'ts=7 level=INFO msg=handled correlation_id=ord-1 path=/orders']]);
});

test('valid header is reused case-insensitively', async () => {
  const f = fixture();
  const response = await f.service({ method: 'GET', path: '/', headers: { 'x-CORRELATION-id': 'abc' } });
  assert.equal(f.seen[0].correlationId, 'abc');
  assert.equal(response.headers[CORRELATION_HEADER], 'abc');
});

for (const bad of ['', 'x'.repeat(65), 'a b', 'a\r\nb']) {
  test(`invalid header is replaced and a warning logged: ${JSON.stringify(bad)}`, async () => {
    const f = fixture('json');
    const response = await f.service({ method: 'GET', path: '/', headers: { [CORRELATION_HEADER]: bad } });
    assert.equal(response.headers[CORRELATION_HEADER], 'ord-1');
    assert.deepEqual(f.lines[0], ['orders', '{"ts":7,"level":"WARN","msg":"invalid correlation id replaced","correlation_id":"ord-1"}']);
    if (bad) assert.ok(f.lines.every(([, l]) => !l.includes(bad)));
  });
}

test('handler sees the id in its request headers', async () => {
  const received = [];
  const mw = new CorrelationMiddleware({ service: 's', idGenerator: sequentialIds('g-'), clock: () => 0, sink: () => {} });
  await mw.wrap((req) => {
    received.push(req);
    return { status: 204 };
  })({ method: 'GET', path: '/', headers: { 'X-CORRELATION-ID': 'bad id' } });
  assert.deepEqual(received[0].headers, { [CORRELATION_HEADER]: 'g-1' });
});

test('downstream call carries the same id', async () => {
  const seen = [];
  const pay = new CorrelationMiddleware({ service: 'payments', idGenerator: sequentialIds('pay-'), clock: () => 0, sink: () => {} })
    .wrap((req, ctx) => {
      seen.push(ctx.correlationId);
      return { status: 200 };
    });
  const orders = new CorrelationMiddleware({ service: 'orders', idGenerator: sequentialIds('ord-'), clock: () => 0, sink: () => {} })
    .wrap((req, ctx) => {
      const out = ctx.outgoing({ method: 'POST', path: '/pay', headers: { 'x-correlation-id': 'stale' } });
      assert.deepEqual(out.headers, { [CORRELATION_HEADER]: ctx.correlationId });
      return ctx.call(pay, { method: 'POST', path: '/pay' });
    });
  await orders({ method: 'GET', path: '/' });
  assert.deepEqual(seen, ['ord-1']);
});

test('log overrides a correlation_id field and rejects unknown levels', async () => {
  const f = fixture();
  await f.middleware.wrap((req, ctx) => {
    ctx.log('ERROR', 'boom', { correlation_id: 'forged' });
    assert.throws(() => ctx.log('FATAL', 'nope'), RangeError);
    return { status: 500 };
  })({ method: 'GET', path: '/' });
  assert.deepEqual(f.lines, [['orders', 'ts=7 level=ERROR msg=boom correlation_id=ord-1']]);
});

test('unknown log format is rejected', () => {
  assert.throws(() => new CorrelationMiddleware({ service: 's', idGenerator: () => 'x', clock: () => 0, sink: () => {}, logFormat: 'xml' }), RangeError);
});
