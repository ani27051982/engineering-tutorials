/**
 * Unit tests for chat.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { estimate } from '../../src/capacity.js';
import { REPLAY_LIMIT } from '../../src/chat.js';
import { ChatError } from '../../src/errors.js';
import { makeChat, recorder } from '../../scripts/scenarios.js';

const status = (code) => (err) => err instanceof ChatError && err.status === code;

describe('ChatService', () => {
  it('fans a message out to every member inbox, sender included', () => {
    const { app } = makeChat();
    const g = app.createGroup('ana', { name: 'T', members: ['bob', 'cara'] });
    app.send('bob', g.id, { body: 'hi', clientMsgId: '1' });
    for (const u of ['ana', 'bob', 'cara']) assert.equal(app.inbox.latest(u), 1);
  });

  it('pushes to connected devices and counts that as delivered', () => {
    const { app } = makeChat();
    const { id } = app.openDirect('ana', 'bob');
    const phone = recorder();
    app.connect('bob', 'phone', phone);
    app.send('ana', id, { body: 'hi', clientMsgId: '1' });
    assert.deepEqual(phone.events.map((e) => [e.event, e.id]), [['message', 1]]);
    assert.equal(app.receiptStatus('ana', id, 1).status, 'delivered');
  });

  it('leaves the message at sent when the recipient is offline, until they sync', () => {
    const { app } = makeChat();
    const { id } = app.openDirect('ana', 'bob');
    const anaPhone = recorder();
    app.connect('ana', 'phone', anaPhone);
    app.send('ana', id, { body: 'hi', clientMsgId: '1' });
    assert.equal(app.receiptStatus('ana', id, 1).status, 'sent');
    const r = app.sync('bob', 'laptop');
    assert.equal(r.entries.length, 1);
    assert.equal(app.receiptStatus('ana', id, 1).status, 'delivered');
    assert.ok(anaPhone.events.some((e) => e.event === 'receipt' && e.data.user === 'bob' && e.data.delivered === 1));
  });

  it('does not fan out a retried message twice', () => {
    const { app } = makeChat();
    const { id } = app.openDirect('ana', 'bob');
    const phone = recorder();
    app.connect('bob', 'phone', phone);
    app.send('ana', id, { body: 'hi', clientMsgId: 'x' });
    const retry = app.send('ana', id, { body: 'hi', clientMsgId: 'x' });
    assert.equal(retry.duplicate, true);
    assert.equal(app.inbox.latest('bob'), 1);
    assert.equal(phone.events.filter((e) => e.event === 'message').length, 1);
  });

  it('marks read and validates the seq', () => {
    const { app } = makeChat();
    const { id } = app.openDirect('ana', 'bob');
    app.send('ana', id, { body: 'a', clientMsgId: '1' });
    app.send('ana', id, { body: 'b', clientMsgId: '2' });
    assert.deepEqual(app.markRead('bob', id, 2), { delivered: 2, read: 2 });
    assert.equal(app.receiptStatus('ana', id, 1).status, 'read');
    assert.throws(() => app.markRead('bob', id, 3), status(400));
    assert.throws(() => app.markRead('bob', id, 0), status(400));
    assert.throws(() => app.markRead('eve', id, 1), status(404));
    assert.throws(() => app.receiptStatus('ana', id, 9), status(404));
  });

  it('replays missed messages on connect, from Last-Event-ID or the cursor', () => {
    const { app } = makeChat();
    const { id } = app.openDirect('ana', 'bob');
    for (let i = 1; i <= 4; i++) app.send('ana', id, { body: `${i}`, clientMsgId: `${i}` });
    app.ack('bob', 'laptop', 1);
    const fromCursor = recorder();
    assert.deepEqual(app.connect('bob', 'laptop', fromCursor), { replayed: 3, resync: false });
    const fromHeader = recorder();
    app.connect('bob', 'tablet', fromHeader, { lastEventId: 3 });
    assert.deepEqual(fromHeader.events.filter((e) => e.event === 'message').map((e) => e.id), [4]);
    const bogus = recorder();
    app.connect('bob', 'tv', bogus, { lastEventId: 99 });
    assert.equal(bogus.events.filter((e) => e.event === 'message').length, 4, 'a future id falls back to the cursor');
  });

  it('caps the replay and asks the device to resync', () => {
    const { app } = makeChat();
    const { id } = app.openDirect('ana', 'bob');
    for (let i = 0; i < REPLAY_LIMIT + 2; i++) app.send('ana', id, { body: 'x', clientMsgId: `m${i}` });
    const phone = recorder();
    assert.deepEqual(app.connect('bob', 'phone', phone), { replayed: REPLAY_LIMIT, resync: true });
    assert.deepEqual(phone.events.at(-1), { event: 'resync', data: { latest: REPLAY_LIMIT + 2 } });
  });

  it('announces presence transitions to contacts only', () => {
    const { app, clock } = makeChat();
    app.openDirect('ana', 'bob');
    const bobPhone = recorder();
    const strangerPhone = recorder();
    app.connect('bob', 'phone', bobPhone);
    app.connect('zed', 'phone', strangerPhone);
    const anaPhone = recorder();
    app.connect('ana', 'phone', anaPhone);
    clock.advance(10_000);
    app.heartbeat('ana', 'phone');
    assert.deepEqual(bobPhone.events.map((e) => [e.event, e.data.user, e.data.online]), [['presence', 'ana', true]]);
    assert.equal(strangerPhone.events.length, 0);
    assert.deepEqual(app.contacts('ana'), ['bob']);
    app.disconnect('ana', 'phone', anaPhone);
    assert.deepEqual(bobPhone.events.at(-1).data.online, false);
    clock.advance(30_000);
    assert.deepEqual(app.sweepPresence(), ['bob', 'zed']);
  });
});

describe('capacity estimate', () => {
  it('derives rates, storage and connection counts from the assumptions', () => {
    const e = estimate();
    assert.equal(e.messagesPerDay, 4e9);
    assert.equal(e.messagesPerSecond, 46_296);
    assert.equal(e.peakInboxWritesPerSecond, 416_667);
    assert.equal(e.connectionServers, 300);
    assert.equal(estimate({ dailyActiveUsers: 1e6, connectionsPerServer: 1e6 }).connectionServers, 1);
  });
});
