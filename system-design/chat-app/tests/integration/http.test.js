/**
 * Integration: the real service on a 127.0.0.1 node:http server, with live
 * Server-Sent Events streams, offline sync, receipts and presence together.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import http from 'node:http';
import net from 'node:net';
import { after, before, describe, it } from 'node:test';
import { buildApp } from '../../src/index.js';
import { Registry } from '../../src/metrics.js';
import { MAX_STREAM_BUFFER_BYTES, createHandler, stopServer } from '../../src/service.js';
import { openEvents, startServer } from './client.js';

describe('chat over HTTP and Server-Sent Events', () => {
  let s;
  before(async () => {
    s = await startServer();
  });
  after(() => s.close());

  it('delivers a direct message live and turns the ticks blue when read', async () => {
    const bob = await openEvents(s.base, 'bob', { device: 'phone' });
    assert.equal(bob.status, 200);
    assert.match(bob.headers['content-type'], /^text\/event-stream/);
    const ana = await openEvents(s.base, 'ana', { device: 'phone' });

    const dm = await s.json('ana', 'POST', '/conversations', { type: 'direct', with: 'bob' });
    assert.equal(dm.status, 200);
    assert.equal(dm.body.id, 'dm:ana:bob');
    const sent = await s.json('ana', 'POST', `/conversations/${dm.body.id}/messages`, { body: 'Lunch?', clientMsgId: 'c-1' });
    assert.equal(sent.status, 201);
    assert.equal(sent.body.message.seq, 1);

    const pushed = await bob.next((e) => e.event === 'message');
    assert.equal(pushed.id, '1');
    assert.equal(pushed.data.body, 'Lunch?');
    assert.equal((await ana.next((e) => e.event === 'receipt')).data.delivered, 1);
    assert.equal((await s.json('ana', 'GET', `/conversations/${dm.body.id}/messages/1/receipts`)).body.status, 'delivered');

    const read = await s.json('bob', 'POST', `/conversations/${dm.body.id}/read`, { seq: 1 });
    assert.deepEqual(read.body, { delivered: 1, read: 1 });
    assert.deepEqual((await ana.next((e) => e.event === 'receipt')).data, { conversationId: 'dm:ana:bob', user: 'bob', delivered: 1, read: 1 });
    assert.equal((await s.json('ana', 'GET', `/conversations/${dm.body.id}/messages/1/receipts`)).body.status, 'read');
    bob.close();
    ana.close();
  });

  it('lets an offline device catch up with /sync and its own cursor', async () => {
    const g = await s.json('dan', 'POST', '/conversations', { type: 'group', name: 'Book club', members: ['eve', 'fay'] });
    assert.equal(g.status, 201);
    for (let i = 1; i <= 3; i++) await s.call('dan', 'POST', `/conversations/${g.body.id}/messages`, { body: `chapter ${i}`, clientMsgId: `d${i}` });
    assert.equal((await s.json('dan', 'GET', `/conversations/${g.body.id}/messages/3/receipts`)).body.status, 'sent');

    const first = await s.json('eve', 'GET', '/sync?limit=2', undefined, { device: 'laptop' });
    assert.deepEqual(first.body.entries.map((e) => e.seq), [1, 2]);
    assert.equal(first.body.hasMore, true);
    assert.deepEqual((await s.json('eve', 'POST', '/sync/ack', { cursor: first.body.nextCursor }, { device: 'laptop' })).body, { cursor: 2 });
    const rest = await s.json('eve', 'GET', '/sync', undefined, { device: 'laptop' });
    assert.deepEqual(rest.body.entries.map((e) => e.seq), [3]);
    assert.equal((await s.json('eve', 'GET', '/sync', undefined, { device: 'phone' })).body.entries.length, 3, 'other device, own cursor');

    const receipt = (await s.json('dan', 'GET', `/conversations/${g.body.id}/messages/3/receipts`)).body;
    assert.deepEqual(receipt.recipients, [{ user: 'eve', status: 'delivered' }, { user: 'fay', status: 'sent' }]);
    const history = await s.json('fay', 'GET', `/conversations/${g.body.id}/messages?after=1&limit=5`);
    assert.deepEqual(history.body.messages.map((m) => m.body), ['chapter 2', 'chapter 3']);
  });

  it('resumes a dropped stream from Last-Event-ID', async () => {
    const { body: dm } = await s.json('gus', 'POST', '/conversations', { type: 'direct', with: 'hal' });
    for (let i = 1; i <= 3; i++) await s.call('gus', 'POST', `/conversations/${dm.id}/messages`, { body: `n${i}`, clientMsgId: `${i}` });
    const hal = await openEvents(s.base, 'hal', { device: 'tab', lastEventId: 1 });
    const replayed = [await hal.next((e) => e.event === 'message'), await hal.next((e) => e.event === 'message')];
    assert.deepEqual(replayed.map((e) => [e.id, e.data.body]), [['2', 'n2'], ['3', 'n3']]);
    hal.close();
  });

  it('orders concurrent senders by one sequence and streams them in that order', async () => {
    const { body: g } = await s.json('ivy', 'POST', '/conversations', { type: 'group', name: 'Race', members: ['jon', 'kim'] });
    const kim = await openEvents(s.base, 'kim');
    const posts = [];
    for (let i = 0; i < 40; i++) {
      for (const user of ['ivy', 'jon']) posts.push(s.json(user, 'POST', `/conversations/${g.id}/messages`, { body: `${user} ${i}`, clientMsgId: `${user}-${i}` }));
    }
    const results = await Promise.all(posts);
    assert.ok(results.every((r) => r.status === 201));
    assert.deepEqual(results.map((r) => r.body.message.seq).sort((a, b) => a - b), Array.from({ length: 80 }, (_, i) => i + 1));
    const streamed = [];
    for (let i = 0; i < 80; i++) streamed.push((await kim.next((e) => e.event === 'message')).data.seq);
    assert.deepEqual(streamed, Array.from({ length: 80 }, (_, i) => i + 1));
    kim.close();
  });

  it('treats a retried clientMsgId as the same message', async () => {
    const { body: dm } = await s.json('lea', 'POST', '/conversations', { type: 'direct', with: 'max' });
    const a = await s.json('lea', 'POST', `/conversations/${dm.id}/messages`, { body: 'once', clientMsgId: 'same' });
    const b = await s.json('lea', 'POST', `/conversations/${dm.id}/messages`, { body: 'once', clientMsgId: 'same' });
    assert.equal(a.status, 201);
    assert.equal(b.status, 200);
    assert.equal(b.body.duplicate, true);
    assert.equal(b.body.message.seq, a.body.message.seq);
  });

  it('tracks presence from heartbeats and tells contacts when it ends', async () => {
    await s.call('ned', 'POST', '/conversations', { type: 'direct', with: 'ola' });
    const ola = await openEvents(s.base, 'ola');
    assert.equal((await s.json('ned', 'POST', '/presence/heartbeat', undefined, { device: 'phone' })).body.online, true);
    assert.deepEqual((await ola.next((e) => e.event === 'presence')).data.online, true);
    assert.equal((await s.json('ola', 'GET', '/presence/ned')).body.devices, 1);
    s.clock.advance(30_000);
    s.app.sweepPresence();
    const offline = await ola.next((e) => e.event === 'presence' && e.data.user === 'ned');
    assert.equal(offline.data.online, false);
    assert.equal((await s.json('ola', 'GET', '/presence/ned')).body.lastSeen, offline.data.lastSeen);
    ola.close();
  });

  it('maps bad requests to the right status codes', async () => {
    const { body: dm } = await s.json('pat', 'POST', '/conversations', { type: 'direct', with: 'quin' });
    const path = `/conversations/${dm.id}/messages`;
    assert.equal((await s.call(undefined, 'GET', '/conversations')).status, 401);
    assert.equal((await s.call('bad user', 'GET', '/conversations')).status, 401);
    assert.equal((await s.call('pat', 'GET', '/conversations', undefined, { device: 'bad device' })).status, 400);
    assert.equal((await s.call('eve', 'GET', path)).status, 404, 'non-members cannot tell the conversation exists');
    assert.equal((await s.call('pat', 'POST', path, '{oops')).status, 400);
    assert.equal((await s.call('pat', 'POST', path, '[]')).status, 400);
    assert.equal((await s.call('pat', 'POST', path, { body: 'x' })).status, 400);
    assert.equal((await s.call('pat', 'POST', path, 'x', { headers: { 'content-type': 'text/plain' } })).status, 415);
    assert.equal((await s.call('pat', 'POST', path, { body: 'x'.repeat(20_000), clientMsgId: '1' })).status, 413);
    assert.equal((await s.call('pat', 'GET', `${path}?after=abc`)).status, 400);
    assert.equal((await s.call('pat', 'GET', `${path}/9/receipts`)).status, 404);
    assert.equal((await s.call('pat', 'POST', '/conversations', { type: 'channel' })).status, 400);
    assert.equal((await s.call('pat', 'POST', '/sync/ack', { cursor: 999 })).status, 400);
    assert.equal((await s.call('pat', 'PUT', path, {})).status, 405);
    assert.equal((await s.call('pat', 'POST', '/events')).status, 405);
    assert.equal((await s.call('pat', 'GET', '/nope')).status, 404);
    assert.equal((await s.call('pat', 'GET', '/conversations/%E0%A4%A')).status, 400);
    assert.equal((await s.call('pat', 'GET', '/presence/zed')).status, 404, 'presence is for contacts');
    assert.equal((await s.call('pat', 'GET', '/presence/pat')).status, 200, 'and for yourself');
    const health = await s.json(undefined, 'GET', '/health');
    assert.equal(health.body.status, 'ok');
  });

  it('lists conversations and manages group members over HTTP', async () => {
    const { body: g } = await s.json('rae', 'POST', '/conversations', { type: 'group', name: 'Trip', members: ['sam'] });
    assert.equal((await s.json('sam', 'POST', `/conversations/${encodeURIComponent(g.id)}/members`, { user: 'tom' })).body.members.length, 3);
    assert.equal((await s.call('sam', 'DELETE', `/conversations/${g.id}/members/tom`)).status, 403);
    assert.deepEqual((await s.json('rae', 'DELETE', `/conversations/${g.id}/members/tom`)).body.members, ['rae', 'sam']);
    assert.deepEqual((await s.json('sam', 'GET', '/conversations')).body.conversations.map((c) => c.id), [g.id]);
    assert.equal((await s.json('sam', 'GET', `/conversations/${g.id}`)).body.name, 'Trip');
  });
});

/** Resolves when `condition` holds; the deadline only stops a broken test from hanging. */
async function until(condition, what) {
  const deadline = performance.now() + 10_000;
  while (!condition()) {
    if (performance.now() > deadline) throw new Error(`timed out: ${what}`);
    await new Promise((resolve) => setTimeout(resolve, 2));
  }
}

describe('connections that misbehave', () => {
  let app;
  let server;
  let port;
  let metrics;
  let streams; // the server side of every GET /events, in order
  const sockets = [];
  before(async () => {
    app = buildApp();
    metrics = new Registry();
    streams = [];
    const handler = createHandler(app, { keepAliveMs: 5, metrics });
    server = http.createServer((req, res) => {
      if (req.url === '/events') streams.push(res);
      return handler(req, res);
    });
    await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
    port = server.address().port;
  });
  after(() => {
    for (const s of sockets) s.destroy();
    return stopServer(server, app);
  });

  /** A raw connection that sends `text`; `read: false` never reads, like a phone in a tunnel. */
  const raw = (text, { read = true } = {}) => {
    const socket = net.connect(port, '127.0.0.1');
    socket.on('error', () => {});
    sockets.push(socket);
    const out = { socket, text: '' };
    if (read) socket.on('data', (d) => { out.text += d; });
    else socket.pause();
    socket.write(text);
    return out;
  };
  const events = (user) => `GET /events HTTP/1.1\r\nHost: x\r\nX-User-Id: ${user}\r\nX-Device-Id: phone\r\n\r\n`;
  const healthy = async () => assert.equal((await fetch(`http://127.0.0.1:${port}/health`)).status, 200);

  /** Opens a stream that nobody reads and sends to it until `done(res)`. */
  async function stalledStream(user, done) {
    const { id } = app.openDirect('ana', user);
    const n = streams.length;
    raw(events(user), { read: false });
    await until(() => app.hub.isConnected(user), 'the stream to open');
    const res = streams[n];
    let queued = 0;
    for (let i = 0; i < 20_000 && !done(res); i += 10) {
      for (let j = i; j < i + 10; j++) {
        app.send('ana', id, { body: 'x'.repeat(4000), clientMsgId: `m${j}` });
        queued = Math.max(queued, res.writableLength);
      }
      // Give the socket a turn: what is still queued after it does not fit into the connection.
      await new Promise((resolve) => setImmediate(resolve));
    }
    return { res, queued };
  }

  it('survives a stalled stream that is replaced, and frees the old connection', async () => {
    // The old response still holds unsent bytes when the phone reconnects. A
    // keep-alive ping written to it after end() used to stop the whole server.
    const { res } = await stalledStream('bob', (r) => r.writableLength > 200_000);
    assert.ok(res.writableLength > 200_000, 'the stream is stalled');
    const fresh = raw(events('bob'));
    await until(() => (fresh.text.match(/: ping/g) ?? []).length >= 3, 'three pings on the new stream');
    await until(() => res.closed, 'the old connection to close');
    assert.equal(app.hub.size, 1, 'the new stream is the registered one');
    await healthy();
  });

  it('drops a stream whose reader is too slow instead of queueing without limit', async () => {
    const { res, queued } = await stalledStream('cara', () => !app.hub.isConnected('cara'));
    assert.equal(app.hub.isConnected('cara'), false);
    assert.equal(res.destroyed, true);
    assert.ok(queued < MAX_STREAM_BUFFER_BYTES + 20_000, `queued ${queued} bytes`);
    assert.ok(app.inbox.latest('cara') > 0, 'the messages are in the inbox, to resume from');
    await healthy();
  });

  it('answers a target that is not a URL with 400', async () => {
    const r = raw('GET // HTTP/1.1\r\nHost: x\r\nX-User-Id: ana\r\n\r\n');
    await until(() => r.text.includes('}'), 'an answer');
    assert.match(r.text, /^HTTP\/1\.1 400 /);
    assert.match(r.text, /\{"error":"malformed path"\}$/);
    await healthy();
  });

  it('counts an upload the client gave up as 499, not as a server error', async () => {
    const aborted = metrics.counter('http_requests_total');
    const r = raw('POST /conversations HTTP/1.1\r\nHost: x\r\nX-User-Id: ana\r\nContent-Type: application/json\r\nContent-Length: 100\r\n\r\n{"type"');
    let received = false;
    server.once('request', () => { received = true; });
    await until(() => received, 'the request to arrive');
    r.socket.destroy();
    await until(() => aborted.get({ route: 'conversations', status: '499' }) + aborted.get({ route: 'conversations', status: '500' }) === 1, 'the request to be counted');
    assert.equal(aborted.get({ route: 'conversations', status: '499' }), 1);
  });
});
