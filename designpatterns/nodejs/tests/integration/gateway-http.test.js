// Integration 6: the API gateway over real HTTP on localhost (node:http).
//
// Uses http.request rather than fetch so that proxy settings in the
// environment can never intercept a loopback call.
//
// Author: Animesh Kumar Dubey
import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import http from 'node:http';
import { ApiGateway, createHttpServer } from '../../microservices/apigateway/api-gateway.js';
import { CircuitOpenError } from '../../microservices/circuitbreaker/circuit-breaker.js';

let server;
let port;

before(async () => {
  const gateway = new ApiGateway()
    .route('/users', 'user-service')
    .route('/users/admin', 'admin-service')
    .route('/echo', 'echo-service')
    .route('/down', 'down-service')
    .register('user-service', (req) => ({ status: 200, headers: { 'content-type': 'text/plain' }, body: `user-service ${req.path}` }))
    .register('admin-service', () => ({ status: 200, body: 'admin-service' }))
    .register('echo-service', (req) => ({ status: 201, body: `${req.method} ${req.body}` }))
    .register('down-service', () => {
      throw new CircuitOpenError(1000);
    });
  server = createHttpServer(gateway);
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  port = server.address().port;
});

after(() => new Promise((resolve) => server.close(resolve)));

/**
 * @param {string} method
 * @param {string} path
 * @param {string} [body]
 * @returns {Promise<{status: number, headers: http.IncomingHttpHeaders, body: string}>}
 */
function request(method, path, body) {
  return new Promise((resolve, reject) => {
    const req = http.request({ host: '127.0.0.1', port, method, path, agent: false }, (res) => {
      let data = '';
      res.setEncoding('utf8');
      res.on('data', (chunk) => (data += chunk));
      res.on('end', () => resolve({ status: res.statusCode, headers: res.headers, body: data }));
    });
    req.on('error', reject);
    if (body !== undefined) req.write(body);
    req.end();
  });
}

test('routes by longest prefix over HTTP and returns a request id', async () => {
  const users = await request('GET', '/users/42?verbose=1');
  assert.equal(users.status, 200);
  assert.equal(users.body, 'user-service /users/42?verbose=1');
  assert.match(users.headers['x-request-id'], /^req-\d+$/);
  const admin = await request('GET', '/users/admin/audit');
  assert.equal(admin.body, 'admin-service');
});

test('unknown paths get 404 over HTTP', async () => {
  const res = await request('GET', '/usersx');
  assert.equal(res.status, 404);
});

test('method and body are forwarded', async () => {
  const res = await request('POST', '/echo', 'hello');
  assert.equal(res.status, 201);
  assert.equal(res.body, 'POST hello');
});

test('an open circuit becomes 503 over HTTP', async () => {
  const res = await request('GET', '/down');
  assert.equal(res.status, 503);
});
