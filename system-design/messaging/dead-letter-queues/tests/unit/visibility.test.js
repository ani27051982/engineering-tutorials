/**
 * The SQS-style queue: visibility timeout, receive count, maxReceiveCount
 * redrive to a DLQ, stale receipts and heartbeats.
 *
 * Author: Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { SimClock } from '../../src/clock.js';
import { runConsumers, VisibilityQueue } from '../../src/visibility.js';

describe('VisibilityQueue', () => {
  it('a received message is invisible until the timeout, then comes back with a higher count', () => {
    const clock = new SimClock();
    const q = new VisibilityQueue({ clock, visibilityTimeoutMs: 30_000, maxReceiveCount: 3 });
    q.send('m1', 'hello');
    const [a] = q.receive();
    assert.equal(a.receiveCount, 1);
    assert.deepEqual(q.receive(), []);
    clock.run(30_000);
    const [b] = q.receive();
    assert.equal(b.receiveCount, 2);
    assert.equal(q.delete('m1', a.receipt), false, 'the first receipt is stale');
    assert.equal(q.delete('m1', b.receipt), true);
    assert.equal(q.depth, 0);
  });

  it('after maxReceiveCount receives the next receive moves it to the DLQ', () => {
    const clock = new SimClock();
    const q = new VisibilityQueue({ clock, visibilityTimeoutMs: 1_000, maxReceiveCount: 2 });
    q.send('m1', 'poison');
    q.receive();
    clock.run(1_000);
    q.receive();
    clock.run(2_000);
    assert.deepEqual(q.receive(), []);
    assert.equal(q.dlq.length, 1);
    assert.equal(q.dlq[0].receiveCount, 2);
  });

  it('a heartbeat (changeVisibility) keeps a slow message invisible', () => {
    const clock = new SimClock();
    const q = new VisibilityQueue({ clock, visibilityTimeoutMs: 30_000, maxReceiveCount: 3 });
    q.send('m1', 45_000);
    const { effects } = runConsumers({ clock, queue: q, consumers: 3, work: (ms) => ms, heartbeatMs: 10_000, untilMs: 200_000 });
    clock.run(200_000);
    assert.equal(effects.get('m1'), 1);
    assert.equal(q.stats.extended >= 4, true);
    assert.equal(q.dlq.length, 0);
  });

  it('rejects a maxReceiveCount below 1', () => {
    assert.throws(() => new VisibilityQueue({ clock: new SimClock(), maxReceiveCount: 0 }), RangeError);
  });
});
