/**
 * Integration: GET /metrics, request ids and structured logs on the real
 * node:http server, and a short version of the real HTTP load run.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { after, before, describe, it } from 'node:test';
import { httpLoad } from '../../scripts/http-load.js';
import { buildApp } from '../../src/index.js';
import { createLogger } from '../../src/log.js';
import { Registry } from '../../src/metrics.js';
import { createServer, routeOf, stopServer } from '../../src/service.js';
import { openEvents } from './client.js';

describe('observability over HTTP', () => {
  let server;
  let app;
  let base;
  const lines = [];
  before(async () => {
    app = buildApp();
    server = createServer(app, { keepAliveMs: 0, metrics: new Registry(), logger: createLogger({ sink: (l) => lines.push(JSON.parse(l)), base: { service: 'chat-app' } }) });
    await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
    base = `http://127.0.0.1:${server.address().port}`;
  });
  after(() => stopServer(server, app));

  const post = (user, path, body, headers = {}) => fetch(`${base}${path}`, { method: 'POST', headers: { 'x-user-id': user, 'content-type': 'application/json', ...headers }, body: JSON.stringify(body) });

  it('exposes Prometheus metrics that follow the traffic', async () => {
    const bob = await openEvents(base, 'bob', { device: 'phone' });
    await post('ana', '/conversations', { type: 'direct', with: 'bob' });
    assert.equal((await post('ana', '/conversations/dm:ana:bob/messages', { body: 'hi', clientMsgId: 'm1' })).status, 201);
    assert.equal((await post('ana', '/conversations/dm:ana:bob/messages', { body: 'hi', clientMsgId: 'm1' })).status, 200);
    await bob.next((e) => e.event === 'message');
    assert.equal((await fetch(`${base}/conversations`)).status, 401);

    const res = await fetch(`${base}/metrics`);
    assert.equal(res.status, 200);
    assert.match(res.headers.get('content-type'), /^text\/plain; version=0\.0\.4/);
    const text = await res.text();
    assert.match(text, /^chat_messages_total\{result="stored"\} 1$/m);
    assert.match(text, /^chat_messages_total\{result="duplicate"\} 1$/m);
    assert.match(text, /^chat_events_pushed_total\{event="message"\} 1$/m);
    assert.match(text, /^chat_open_streams 1$/m);
    assert.match(text, /^chat_online_users 1$/m);
    assert.match(text, /^http_requests_total\{route="messages",status="201"\} 1$/m);
    assert.match(text, /^http_requests_total\{route="messages",status="200"\} 1$/m);
    assert.match(text, /^http_requests_total\{route="conversations",status="401"\} 1$/m);
    assert.match(text, /^http_request_duration_seconds_count\{route="messages"\} 2$/m);
    assert.doesNotMatch(text, /dm:ana:bob/, 'no conversation id ever becomes a label');
    bob.close();
  });

  it('echoes a well-formed X-Request-Id, makes one otherwise, and logs it', async () => {
    const r1 = await post('ana', '/presence/heartbeat', {}, { 'x-request-id': 'lb-123' });
    assert.equal(r1.headers.get('x-request-id'), 'lb-123');
    const r2 = await post('ana', '/presence/heartbeat', {}, { 'x-request-id': 'bad id with spaces' });
    assert.notEqual(r2.headers.get('x-request-id'), 'bad id with spaces');
    const line = lines.find((l) => l.requestId === 'lb-123');
    assert.deepEqual({ ...line, ts: undefined, ms: undefined }, { ts: undefined, level: 'info', msg: 'request', service: 'chat-app', requestId: 'lb-123', method: 'POST', route: 'heartbeat', status: 200, ms: undefined });
  });

  it('labels routes from a fixed set', () => {
    assert.equal(routeOf('/conversations/g1/messages/3/receipts'), 'receipts');
    assert.equal(routeOf('/conversations/g1/members/bob'), 'members');
    assert.equal(routeOf('/presence/bob'), 'presence');
    assert.equal(routeOf('/anything/else'), 'other');
  });
});

describe('real HTTP load run (short)', () => {
  it('delivers every message once and in order, and /metrics adds up', async () => {
    const r = await httpLoad({ users: 10, groups: 3, groupSize: 4, clients: 8, messages: 300 });
    assert.deepEqual(r.problems, []);
    assert.equal(r.requests, 300);
    assert.equal(r.metricsStored + r.retries, 300);
    assert.ok(r.eventsDelivered > 300);
  });
});
