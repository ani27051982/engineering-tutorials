/**
 * Integration: the real service on a 127.0.0.1 node:http server, with live
 * Server-Sent Events streams, offline sync, receipts and presence together.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { after, before, describe, it } from 'node:test';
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
