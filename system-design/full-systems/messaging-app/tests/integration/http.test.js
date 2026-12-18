/**
 * The HTTP API on a real server (127.0.0.1, port 0, real timers) with real
 * devices talking to it through HttpTransport. Waits poll the server's
 * state; nothing asserts on wall-clock speed.
 *
 * Author: Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { after, before, describe, it } from 'node:test';
import { realClock, secureBytes } from '../../src/clock.js';
import { Device } from '../../src/device.js';
import { startServer } from '../../src/index.js';
import { HttpTransport } from '../../src/transport.js';
import { metricSum } from '../../scripts/http-load.js';

const TOKEN = 'dev-admin-token';
const SECRETS = ['the vault code is 4711', 'meet at the old pier', 'photo of the fireworks'];
let app;
const lines = [];
let n = 0;

before(async () => {
  app = await startServer({ port: 0, gateways: 3, logSink: (l) => lines.push(l) });
});
after(async () => {
  await app.close();
});

const mk = (userId, primary = true) => new Device({ userId: `${userId}${++n}`, rand: secureBytes, clock: realClock, transport: new HttpTransport(app.url, { requestIdPrefix: `t${n}` }), primary, preKeys: 5 });
const device = async (userId) => {
  const d = mk(userId);
  await d.register();
  return d;
};
const req = async (method, path, { body, token, headers = {} } = {}) => {
  const h = { ...headers };
  if (token) h.authorization = `Bearer ${token}`;
  if (body !== undefined) h['content-type'] = 'application/json';
  const res = await fetch(app.url + path, { method, headers: h, body: body === undefined ? undefined : typeof body === 'string' ? body : JSON.stringify(body) });
  const type = res.headers.get('content-type') ?? '';
  return { status: res.status, headers: res.headers, body: type.includes('json') ? await res.json() : await res.text() };
};

describe('HTTP API', () => {
  it('GET /health shows gateways and shards', async () => {
    const r = await req('GET', '/health');
    assert.equal(r.status, 200);
    assert.equal(r.body.status, 'ok');
    assert.deepEqual(Object.keys(r.body.gateways), ['gw-0', 'gw-1', 'gw-2']);
    assert.equal(r.body.inboxShards, 4);
  });

  it('registration checks the signed device list; every other route needs a device token', async () => {
    assert.equal((await req('POST', '/v1/devices', { body: { deviceList: { userId: 'x', devices: [] }, deviceId: 'x.00000001' } })).status, 400);
    assert.equal((await req('POST', '/v1/devices', { body: 'not json' })).status, 400);
    assert.equal((await req('GET', '/v1/inbox')).status, 401);
    assert.equal((await req('GET', '/v1/inbox', { token: 'f'.repeat(32) })).status, 401);
    assert.equal((await req('DELETE', '/v1/inbox')).status, 405);
    assert.equal((await req('GET', '/v1/nothing')).status, 404);
  });

  it('a parked long poll is woken by a message; the receipt comes back as "delivered", then "read"', async () => {
    const [alice, bob] = [await device('alice'), await device('bob')];
    const dm = alice.dm(bob.userId);
    const waiting = bob.poll({ wait: 10_000 });
    const sent = await alice.sendText(dm, SECRETS[0]);
    const got = await waiting;
    assert.deepEqual(got.map((m) => m.text), [SECRETS[0]]);
    await alice.poll({ wait: 5000 });
    assert.equal(alice.status(dm, sent.seq), 'delivered');
    await bob.markRead(dm);
    await alice.poll({ wait: 5000 });
    assert.equal(alice.status(dm, sent.seq), 'read');
  });

  it('409 names the missing and extra devices; the client refreshes and retries', async () => {
    const [alice, bob] = [await device('alice'), await device('bob')];
    const dm = alice.dm(bob.userId);
    await alice.sendText(dm, 'first');
    const laptop = new Device({ userId: bob.userId, rand: secureBytes, clock: realClock, transport: new HttpTransport(app.url), primary: false, preKeys: 5 });
    await bob.link(laptop, { historyPerConversation: 0 });
    const r = await req('POST', '/v1/messages', { token: alice.transport.token, body: { conversationId: dm, clientMsgId: 'raw-1', devices: [{ deviceId: bob.deviceId, body: 'AAAA' }] } });
    assert.equal(r.status, 409);
    assert.deepEqual(r.body.missing, [laptop.deviceId]);
    const ok = await alice.sendText(dm, SECRETS[1]);
    assert.equal(ok.recipients, 2);
    assert.deepEqual((await laptop.poll({ wait: 5000 })).map((m) => m.text).filter(Boolean).at(-1), SECRETS[1]);
  });

  it('media: ciphertext up, ciphertext down; unknown and malformed ids', async () => {
    const [alice, bob] = [await device('alice'), await device('bob')];
    const photo = Buffer.from(`${SECRETS[2]} ${'#'.repeat(5000)}`);
    await alice.sendMedia(alice.dm(bob.userId), photo, { caption: 'night' });
    const [m] = await bob.poll({ wait: 5000 });
    assert.deepEqual(await bob.downloadMedia(m.media), photo);
    assert.equal((await req('GET', '/v1/media/m-000000000000000000000000', { token: bob.transport.token })).status, 404);
    assert.equal((await req('GET', '/v1/media/not-a-blob-id', { token: bob.transport.token })).status, 400);
  });

  it('presence follows the privacy settings', async () => {
    const [alice, bob] = [await device('alice'), await device('bob')];
    assert.equal((await req('GET', `/v1/presence/${bob.userId}`, { token: alice.transport.token })).body.visible, false, 'contacts only by default');
    assert.equal((await req('PUT', '/v1/contacts', { token: bob.transport.token, body: { contacts: [alice.userId] } })).status, 200);
    assert.equal((await req('GET', `/v1/presence/${bob.userId}`, { token: alice.transport.token })).body.visible, true);
    assert.equal((await req('PUT', '/v1/settings', { token: bob.transport.token, body: { lastSeen: 'nobody' } })).status, 200);
    assert.equal((await req('GET', `/v1/presence/${bob.userId}`, { token: alice.transport.token })).body.visible, false);
    assert.equal((await req('PUT', '/v1/settings', { token: bob.transport.token, body: { lastSeen: 'friends' } })).status, 400);
  });

  it('a gateway crash ends parked polls with 503; the device polls again and lands on a live gateway', async () => {
    const [alice, bob] = [await device('alice'), await device('bob')];
    await bob.poll(); // opens bob's connection
    const at = app.server.gateways.registry.lookup(bob.deviceId);
    assert.ok(at, 'registered');
    assert.equal((await req('POST', `/admin/gateways/${at.gatewayId}/crash`)).status, 401);
    const parked = bob.transport.poll({ wait: 10_000 });
    await new Promise((resolve) => setTimeout(resolve, 50));
    const crash = await req('POST', `/admin/gateways/${at.gatewayId}/crash`, { headers: { 'x-admin-token': TOKEN } });
    assert.equal(crash.status, 200);
    await assert.rejects(parked, (e) => e.network === true);
    await alice.sendText(alice.dm(bob.userId), 'after the crash');
    assert.deepEqual((await bob.poll({ wait: 5000 })).map((m) => m.text), ['after the crash']);
    const now = app.server.gateways.registry.lookup(bob.deviceId);
    assert.notEqual(now.gatewayId, at.gatewayId);
    assert.ok(now.epoch > at.epoch);
    assert.equal((await req('POST', `/admin/gateways/${at.gatewayId}/restart`, { headers: { 'x-admin-token': TOKEN } })).status, 200);
  });

  it('GET /metrics is Prometheus text and counts the traffic', async () => {
    const r = await req('GET', '/metrics');
    assert.equal(r.status, 200);
    assert.match(r.headers.get('content-type'), /^text\/plain; version=0\.0\.4/);
    assert.ok(metricSum(r.body, 'messages_accepted_total') >= 5);
    assert.ok(metricSum(r.body, 'send_device_mismatch_total') >= 1);
    assert.ok(metricSum(r.body, 'message_delivery_seconds_count') >= 4, 'one per acknowledged copy');
    assert.equal(metricSum(r.body, 'http_requests_total', { route: 'messages_send', status: '409' }), metricSum(r.body, 'send_device_mismatch_total'));
  });

  it('logs: one JSON line per request with its request id; no message content, ciphertext or token is ever logged', async () => {
    const r = await req('GET', '/v1/inbox', { headers: { 'x-request-id': 'req-no-token-1' } });
    assert.equal(r.headers.get('x-request-id'), 'req-no-token-1');
    const parsed = lines.map((l) => JSON.parse(l));
    assert.ok(parsed.some((l) => l.requestId === 'req-no-token-1' && l.route === 'inbox_poll' && l.status === 401));
    assert.equal(parsed.filter((l) => l.route === 'health' || l.route === 'metrics').length, 0, 'probes and scrapes are not logged');
    assert.ok(parsed.filter((l) => l.route === 'messages_send').length >= 5);
    const all = lines.join('\n');
    for (const s of SECRETS) assert.equal(all.includes(s), false, `"${s}" leaked into the logs`);
    for (const f of ['"text"', '"body"', '"own"', '"shared"', '"caption"', '"authorization"', '"token"']) assert.equal(all.includes(f), false, `field ${f} in the logs`);
  });
});
