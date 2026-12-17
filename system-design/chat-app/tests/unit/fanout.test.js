/**
 * Unit tests for the delivery backbone: fan-out on write vs on read,
 * resume from cursors, and the cost model behind the threshold.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { ManualClock } from '../../src/clock.js';
import { DeviceClient } from '../../src/device.js';
import { DeliveryService, UserInboxes, fanoutCost, fanoutMode } from '../../src/fanout.js';
import { Gateway, Router, SessionRegistry } from '../../src/gateway.js';
import { PartitionedMessageStore } from '../../src/partitioning.js';

function setup(threshold = 3) {
  const registry = new SessionRegistry();
  const gateways = new Map([['g0', new Gateway('g0', { registry })]]);
  const inboxes = new UserInboxes();
  const store = new PartitionedMessageStore({ partitions: 4, clock: new ManualClock(0) });
  const service = new DeliveryService({ store, inboxes, router: new Router({ registry, gateways }), threshold });
  return { service, inboxes, store, gateways };
}

describe('fan-out policy', () => {
  it('picks write up to the threshold and read above it', () => {
    assert.equal(fanoutMode(100), 'write');
    assert.equal(fanoutMode(101), 'read');
    assert.equal(fanoutMode(4, 3), 'read');
  });

  it('writes inbox pointers only for small conversations', () => {
    const { service, inboxes } = setup();
    service.createConversation('dm', ['ana', 'bob']);
    service.createConversation('big', ['ana', 'bob', 'cara', 'dan']);
    const small = service.send('ana', 'ana.phone', 'dm', { body: 'hi', clientMsgId: '1' });
    const large = service.send('ana', 'ana.phone', 'big', { body: 'hi all', clientMsgId: '2' });
    assert.deepEqual([small.mode, small.inboxWrites], ['write', 2]);
    assert.deepEqual([large.mode, large.inboxWrites], ['read', 0]);
    assert.equal(inboxes.writes, 2);
    assert.deepEqual(service.largeGroupsOf('cara'), ['big']);
  });

  it('does not fan out a retried send again', () => {
    const { service, inboxes } = setup();
    service.createConversation('dm', ['ana', 'bob']);
    service.send('ana', 'ana.phone', 'dm', { body: 'hi', clientMsgId: '1' });
    const again = service.send('ana', 'ana.phone', 'dm', { body: 'hi', clientMsgId: '1' });
    assert.equal(again.duplicate, true);
    assert.equal(inboxes.writes, 2);
  });

  it('refuses senders who are not members', () => {
    const { service } = setup();
    service.createConversation('dm', ['ana', 'bob']);
    assert.throws(() => service.send('eve', 'e', 'dm', { body: 'x', clientMsgId: '1' }), { status: 404 });
  });

  it('returns a push plan instead of delivering when push is off', () => {
    const { service, gateways } = setup();
    gateways.get('g0').connect('bob', 'bob.phone', { send() {}, close() {} });
    service.createConversation('dm', ['ana', 'bob']);
    const r = service.send('ana', 'ana.phone', 'dm', { body: 'hi', clientMsgId: '1' }, { push: false });
    assert.equal(r.route, null);
    assert.deepEqual([...r.plan.byGateway], [['g0', [{ user: 'bob', device: 'bob.phone' }]]]);
  });
});

describe('resume', () => {
  it('reads changed small conversations and every large group after the device cursors', () => {
    const { service } = setup();
    service.createConversation('dm1', ['ana', 'bob']);
    service.createConversation('dm2', ['bob', 'cara']);
    service.createConversation('big', ['ana', 'bob', 'cara', 'dan']);
    service.send('ana', 'a', 'dm1', { body: '1', clientMsgId: '1' });
    service.send('cara', 'c', 'dm2', { body: '2', clientMsgId: '2' });
    service.send('dan', 'd', 'big', { body: '3', clientMsgId: '3' });
    const bob = new DeviceClient('bob', 'bob.phone');
    const first = service.resume('bob', { inboxCursor: bob.inboxCursor, cursors: bob.cursors() });
    assert.deepEqual(first.conversations, ['big', 'dm1', 'dm2']);
    assert.equal(first.reads, 4);
    for (const m of first.messages) bob.receive(m);
    bob.inboxCursor = first.inboxCursor;
    // Only dm1 changes; the next resume reads the inbox, dm1 and the big group.
    service.send('ana', 'a', 'dm1', { body: '4', clientMsgId: '4' });
    const second = service.resume('bob', { inboxCursor: bob.inboxCursor, cursors: bob.cursors() });
    assert.deepEqual(second.conversations, ['big', 'dm1']);
    assert.deepEqual(second.messages.map((m) => m.id), ['dm1:2']);
  });

  it('keeps the old inbox position when a page was cut, so nothing is skipped', () => {
    const { service } = setup();
    service.createConversation('dm', ['ana', 'bob']);
    for (let i = 0; i < 5; i++) service.send('ana', 'a', 'dm', { body: String(i), clientMsgId: String(i) });
    const r = service.resume('bob', { inboxCursor: 0, cursors: {} }, { limit: 2 });
    assert.equal(r.hasMore, true);
    assert.equal(r.inboxCursor, 0);
    const next = service.resume('bob', { inboxCursor: r.inboxCursor, cursors: { dm: 2 } }, { limit: 10 });
    assert.deepEqual(next.messages.map((m) => m.seq), [3, 4, 5]);
    assert.equal(next.inboxCursor, 5);
  });
});

describe('fanoutCost', () => {
  it('favours write for quiet small chats and read for busy big groups', () => {
    const dm = fanoutCost({ members: 2, messagesPerDay: 4, syncsPerMemberPerDay: 20 });
    const big = fanoutCost({ members: 1000, messagesPerDay: 2000, syncsPerMemberPerDay: 20 });
    assert.equal(dm.cheaper, 'write');
    assert.equal(big.cheaper, 'read');
    assert.equal(big.writeMode.inboxWrites, 2_000_000);
    assert.ok(big.gatewayRpcsPerMessage < big.livePushesPerMessage);
  });
});
