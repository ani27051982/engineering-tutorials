// Unit tests: microservices/apigateway (in-process, no network)
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { ApiGateway, RouteTable, prefixMatches, statusFor, REQUEST_ID_HEADER } from '../../microservices/apigateway/api-gateway.js';

test('prefix matching respects segment boundaries', () => {
  assert.equal(prefixMatches('/users', '/users'), true);
  assert.equal(prefixMatches('/users', '/users/42'), true);
  assert.equal(prefixMatches('/users', '/usersx'), false);
  assert.equal(prefixMatches('/', '/anything'), true);
});

test('longest prefix wins regardless of insertion order', () => {
  const table = new RouteTable();
  table.add('/users/admin', 'admin');
  table.add('/users', 'users');
  assert.equal(table.match('/users/admin/x'), 'admin');
  assert.equal(table.match('/users/1'), 'users');
  assert.equal(table.match('/orders'), null);
});

test('query strings are ignored for routing', () => {
  const table = new RouteTable();
  table.add('/users', 'users');
  assert.equal(table.match('/users?page=2'), 'users');
});

test('malformed and duplicate prefixes are rejected', () => {
  const table = new RouteTable();
  assert.throws(() => table.add('users', 's'), TypeError);
  assert.throws(() => table.add('/users/', 's'), TypeError);
  table.add('/users', 's');
  assert.throws(() => table.add('/users', 't'), /duplicate/);
});

test('forwards to the handler and adds a request id', async () => {
  const gateway = new ApiGateway()
    .route('/users', 'user-service')
    .register('user-service', (req) => ({ status: 200, body: `hello ${req.path} ${req.headers[REQUEST_ID_HEADER]}` }));
  const res = await gateway.handle({ path: '/users/1' });
  assert.equal(res.status, 200);
  assert.equal(res.body, 'hello /users/1 req-1');
  assert.equal(res.headers[REQUEST_ID_HEADER], 'req-1');
  const second = await gateway.handle({ path: '/users/2' });
  assert.equal(second.headers[REQUEST_ID_HEADER], 'req-2');
});

test('an incoming request id is preserved', async () => {
  const gateway = new ApiGateway().route('/', 'web').register('web', () => ({ status: 200, body: '' }));
  const res = await gateway.handle({ path: '/', headers: { [REQUEST_ID_HEADER]: 'trace-9' } });
  assert.equal(res.headers[REQUEST_ID_HEADER], 'trace-9');
});

test('404 without a route, 502 without a handler', async () => {
  const gateway = new ApiGateway({ idGenerator: () => 'fixed' }).route('/orders', 'order-service');
  assert.equal((await gateway.handle({ path: '/users' })).status, 404);
  assert.equal((await gateway.handle({ path: '/orders' })).status, 502);
});

test('handler errors map to their statusCode, otherwise 502', async () => {
  const gateway = new ApiGateway()
    .route('/a', 'a')
    .route('/b', 'b')
    .register('a', () => {
      throw Object.assign(new Error('busy'), { statusCode: 503 });
    })
    .register('b', async () => {
      throw new Error('crash');
    });
  assert.equal((await gateway.handle({ path: '/a' })).status, 503);
  assert.equal((await gateway.handle({ path: '/b' })).status, 502);
});

test('method defaults to GET when forwarded', async () => {
  let seen;
  const gateway = new ApiGateway().route('/', 'web').register('web', (req) => {
    seen = req.method;
    return { status: 204 };
  });
  await gateway.handle({ path: '/' });
  assert.equal(seen, 'GET');
});

test('statusFor uses the error, then its cause, then 502', () => {
  assert.equal(statusFor({ statusCode: 429 }), 429);
  assert.equal(statusFor(new Error('wrapped', { cause: { statusCode: 503 } })), 503);
  assert.equal(statusFor({ statusCode: 200 }), 502, '2xx is not an error status');
  assert.equal(statusFor(undefined), 502);
});
