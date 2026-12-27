/**
 * Unit tests for the client half of the delivery guarantee: dedupe by
 * message id, per-conversation ordering with hold-back, gap detection and
 * the outgoing queue.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { DeviceClient, OutgoingQueue } from '../../src/device.js';

const msg = (conversationId, seq) => ({ conversationId, seq, sender: 'x', clientMsgId: `x-${seq}` });

function client(options) {
  const app = [];
  const c = new DeviceClient('bob', 'phone', { onDeliver: (m) => app.push(`${m.conversationId}:${m.seq}`), ...options });
  return { c, app };
}

describe('DeviceClient', () => {
  it('delivers each message once, in conversation order, whatever the arrival order', () => {
    const { c, app } = client();
    assert.equal(c.receive(msg('g1', 1)), 'delivered');
    assert.equal(c.receive(msg('g1', 3)), 'held');
    assert.equal(c.receive(msg('g2', 1)), 'delivered', 'conversations are independent');
    assert.equal(c.receive(msg('g1', 3)), 'duplicate', 'already held');
    assert.equal(c.receive(msg('g1', 2)), 'delivered');
    assert.equal(c.receive(msg('g1', 2)), 'duplicate');
    assert.deepEqual(app, ['g1:1', 'g2:1', 'g1:2', 'g1:3']);
    assert.deepEqual(c.cursors(), { g1: 3, g2: 1 });
    assert.deepEqual(c.stats, { delivered: 4, duplicates: 2, heldBack: 1 });
  });

  it('reports the gaps it is waiting on', () => {
    const { c } = client();
    c.receive(msg('g1', 1));
    c.receive(msg('g1', 5));
    c.receive(msg('g1', 4));
    c.receive(msg('dm', 3));
    assert.deepEqual(c.gaps(), [{ conversationId: 'dm', after: 0, upTo: 2 }, { conversationId: 'g1', after: 1, upTo: 3 }]);
    assert.equal(c.heldCount, 3);
  });

  it('starts a conversation joined late at the join point', () => {
    const { c, app } = client();
    c.joinAt('big', 40);
    assert.equal(c.receive(msg('big', 12)), 'duplicate', 'history before the join is not replayed into the app');
    assert.equal(c.receive(msg('big', 41)), 'delivered');
    assert.deepEqual(app, ['big:41']);
  });

  it('anomaly: without hold-back the app sees a reordered delivery out of order', () => {
    const { c, app } = client({ ordering: false });
    c.receive(msg('g1', 2));
    c.receive(msg('g1', 1));
    c.receive(msg('g1', 1));
    assert.deepEqual(app, ['g1:2', 'g1:1'], 'still deduped, but out of order');
  });

  it('anomaly: without dedupe a replay overlapping a live push reaches the app twice', () => {
    const { c, app } = client({ dedupe: false });
    c.receive(msg('g1', 1));
    c.receive(msg('g1', 1));
    assert.deepEqual(app, ['g1:1', 'g1:1']);
  });
});

describe('OutgoingQueue', () => {
  it('keeps a message until acknowledged and resends it with the same client id', () => {
    const q = new OutgoingQueue('ana.phone', { session: 's1' });
    const a = q.enqueue('g1', 'hello', 10);
    const b = q.enqueue('g1', 'again', 20);
    assert.equal(a.clientMsgId, 'ana.phone-s1-1');
    assert.equal(q.attempt(a.clientMsgId), 1);
    assert.equal(q.attempt(a.clientMsgId), 2);
    assert.deepEqual(q.unacked().map((i) => [i.clientMsgId, i.attempts, i.firstAt]), [['ana.phone-s1-1', 2, 10], ['ana.phone-s1-2', 0, 20]]);
    assert.equal(q.ack(a.clientMsgId), true);
    assert.equal(q.ack(a.clientMsgId), false, 'a second ack (from the retry) is harmless');
    assert.equal(q.size, 1);
    assert.equal(q.attempt('unknown'), 0);
    assert.equal(b.body, 'again');
  });
});
