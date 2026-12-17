// Unit tests: microservices/sidecar
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { AUTHORIZATION_HEADER, Sidecar, SidecarConfig } from '../../microservices/sidecar/sidecar.js';

/** An app that answers the given statuses in order and remembers what it saw. */
function scriptedApp(...statuses) {
  const seen = [];
  const app = (request) => {
    seen.push(request);
    return { status: statuses[Math.min(seen.length - 1, statuses.length - 1)] ?? 200, body: 'orders' };
  };
  return { app, seen };
}

test('adds the bearer token and a generated request id', async () => {
  const { app, seen } = scriptedApp(200);
  const response = await new Sidecar(app, new SidecarConfig({ authToken: 's3cret' })).handle({ path: '/orders' });
  assert.equal(seen[0].headers[AUTHORIZATION_HEADER], 'Bearer s3cret');
  assert.equal(seen[0].headers['x-request-id'], 'req-1');
  assert.equal(seen[0].method, 'GET', 'method defaults to GET');
  assert.deepEqual([response.status, response.headers['x-request-id'], response.body], [200, 'req-1', 'orders']);
});

test('the platform token replaces a client authorization header', async () => {
  const { app, seen } = scriptedApp(200);
  await new Sidecar(app, new SidecarConfig({ authToken: 'platform' })).handle({
    path: '/',
    headers: { Authorization: 'Bearer forged' },
  });
  assert.deepEqual(
    Object.entries(seen[0].headers).filter(([k]) => k.toLowerCase() === 'authorization'),
    [['authorization', 'Bearer platform']],
  );
});

test('an empty token passes the caller headers through', async () => {
  const { app, seen } = scriptedApp(200);
  await new Sidecar(app).handle({ path: '/', headers: { authorization: 'Bearer user', accept: 'text/plain' } });
  assert.equal(seen[0].headers.authorization, 'Bearer user');
  assert.equal(seen[0].headers.accept, 'text/plain');
});

test('injected id generator is used only when the client sent no id', async () => {
  const { app, seen } = scriptedApp(200);
  let n = 0;
  const sidecar = new Sidecar(app, new SidecarConfig(), { idGenerator: () => `id-${++n}` });
  await sidecar.handle({ path: '/', headers: { 'x-request-id': 'trace-7' } });
  await sidecar.handle({ path: '/', headers: { 'x-request-id': '' } });
  await sidecar.handle({ path: '/' });
  assert.deepEqual(seen.map((r) => r.headers['x-request-id']), ['trace-7', 'id-1', 'id-2']);
});

test('a failed GET is retried exactly once', async () => {
  const { app, seen } = scriptedApp(500, 502, 200);
  const sidecar = new Sidecar(app);
  assert.equal((await sidecar.handle({ path: '/orders' })).status, 502);
  assert.equal(seen.length, 2);
  assert.deepEqual(sidecar.log(), ['req-1 GET /orders -> 502 attempts=2']);
});

test('4xx answers are not failures and are not retried', async () => {
  const { app, seen } = scriptedApp(404);
  const sidecar = new Sidecar(app);
  assert.equal((await sidecar.handle({ path: '/orders/9' })).status, 404);
  assert.equal(seen.length, 1);
  assert.deepEqual(sidecar.metrics(), [{ route: 'GET /orders/9', count: 1, errors: 0 }]);
});

test('retries can be switched off', async () => {
  const { app, seen } = scriptedApp(503, 200);
  const sidecar = new Sidecar(app, new SidecarConfig({ retryIdempotent: false }));
  assert.equal((await sidecar.handle({ path: '/' })).status, 503);
  assert.equal(seen.length, 1);
});

test('a crashing app becomes 502 and a GET is retried', async () => {
  let calls = 0;
  const sidecar = new Sidecar(async () => {
    calls += 1;
    if (calls === 1) throw new Error('connection reset');
    return { status: 200, body: 'second time lucky' };
  });
  assert.equal((await sidecar.handle({ path: '/' })).body, 'second time lucky');
  const crashing = new Sidecar(() => {
    throw new Error('boom');
  });
  const response = await crashing.handle({ method: 'DELETE', path: '/x' });
  assert.deepEqual([response.status, response.body], [502, 'app error: boom']);
});

test('metrics are per route, sorted, and errors count final 5xx answers', async () => {
  const statuses = { '/b': 500, '/a': 200 };
  const sidecar = new Sidecar((r) => ({ status: statuses[r.path], body: '' }), new SidecarConfig({ retryIdempotent: false }));
  await sidecar.handle({ path: '/b' });
  await sidecar.handle({ path: '/a' });
  await sidecar.handle({ method: 'POST', path: '/a' });
  await sidecar.handle({ path: '/b' });
  assert.deepEqual(sidecar.metrics(), [
    { route: 'GET /a', count: 1, errors: 0 },
    { route: 'GET /b', count: 2, errors: 2 },
    { route: 'POST /a', count: 1, errors: 0 },
  ]);
});

test('reconfigure changes the concerns, not the app', async () => {
  const { app, seen } = scriptedApp(200);
  const sidecar = new Sidecar(app, new SidecarConfig({ authToken: 'old' }));
  await sidecar.handle({ path: '/' });
  const next = new SidecarConfig({ authToken: 'rotated', retryIdempotent: false });
  sidecar.reconfigure(next);
  assert.equal(sidecar.config(), next);
  await sidecar.handle({ path: '/' });
  assert.deepEqual(seen.map((r) => r.headers.authorization), ['Bearer old', 'Bearer rotated']);
  assert.ok(Object.isFrozen(next));
});

test('log and metrics are copies; a non-function app is rejected', async () => {
  const sidecar = new Sidecar(scriptedApp(200).app);
  await sidecar.handle({ path: '/' });
  sidecar.log().push('forged');
  sidecar.metrics()[0].count = 99;
  assert.equal(sidecar.log().length, 1);
  assert.equal(sidecar.metrics()[0].count, 1);
  assert.throws(() => new Sidecar(null), TypeError);
});
