// Integration 6: the API gateway over real HTTP on localhost (node:http).
//
// Uses http.request rather than fetch so that proxy settings in the
// environment can never intercept a loopback call.
//
// Author: Animesh Kumar Dubey
import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import http from 'node:http';
import net from 'node:net';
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
    .route('/bad-header', 'bad-header-service')
    .register('user-service', (req) => ({ status: 200, headers: { 'content-type': 'text/plain' }, body: `user-service ${req.path}` }))
    .register('admin-service', () => ({ status: 200, body: 'admin-service' }))
    .register('echo-service', (req) => ({ status: 201, body: `${req.method} ${req.body}` }))
    .register('bad-header-service', () => ({ status: 200, headers: { 'x-note': 'line one\nline two' }, body: '' }))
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

/** Sends raw bytes, drops the connection and waits until the server has seen it close. */
async function sendAndHangUp(text) {
  const seenByServer = new Promise((resolve) => server.once('connection', (s) => s.once('close', resolve)));
  const socket = net.connect(port, '127.0.0.1');
  await new Promise((resolve) => socket.write(text, resolve));
  setTimeout(() => socket.destroy(), 20);
  await seenByServer;
}

test('a client that hangs up in the middle of its body does not take the gateway down', async (t) => {
  const crashes = [];
  const onCrash = (err) => crashes.push(err);
  process.prependListener('unhandledRejection', onCrash); // without a listener Node exits here
  t.after(() => process.off('unhandledRejection', onCrash));
  await sendAndHangUp('POST /echo HTTP/1.1\r\nHost: x\r\nContent-Length: 100\r\n\r\nhalf');
  const next = await request('POST', '/echo', 'hello');
  assert.deepEqual([next.status, next.body], [201, 'POST hello']);
  assert.deepEqual(crashes, []);
});

test('a service that answers with an invalid header gives a 502, not a crash', { timeout: 5000 }, async () => {
  const res = await request('GET', '/bad-header');
  assert.equal(res.status, 502);
  assert.match(res.headers['x-request-id'], /^req-\d+$/); // every response carries the id
});
