/**
 * Unit tests for the partitioned, replicated message store: routing,
 * rebalancing, hot-conversation pinning, read-your-writes, fencing and
 * failover.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { ManualClock } from '../../src/clock.js';
import { HashRing, PartitionedMessageStore, StaleEpochError } from '../../src/partitioning.js';

const store = (options = {}) => new PartitionedMessageStore({ clock: new ManualClock(0), ...options });
const send = (s, conv, sender, id) => s.append(conv, sender, { body: `body ${id}`, clientMsgId: id });

describe('HashRing', () => {
  it('maps a key to the same node whatever order nodes were added in', () => {
    const a = new HashRing(['p0', 'p1', 'p2']);
    const b = new HashRing(['p2', 'p0', 'p1']);
    for (let i = 0; i < 200; i++) assert.equal(a.owner(`c${i}`), b.owner(`c${i}`));
  });

  it('spreads keys more evenly with more virtual nodes', () => {
    const spread = (vnodes) => {
      const ring = new HashRing(['p0', 'p1', 'p2', 'p3'], { vnodes });
      const counts = new Map();
      for (let i = 0; i < 4000; i++) counts.set(ring.owner(`c${i}`), (counts.get(ring.owner(`c${i}`)) ?? 0) + 1);
      return Math.max(...counts.values()) / 1000;
    };
    assert.ok(spread(64) < spread(1));
    assert.ok(spread(64) < 1.3);
  });
});

describe('PartitionedMessageStore', () => {
  it('allocates gap-free seqs per conversation on the leader and dedupes retries', () => {
    const s = store();
    assert.equal(send(s, 'g1', 'ana', 'a1').message.seq, 1);
    assert.equal(send(s, 'g2', 'bob', 'b1').message.seq, 1, 'another conversation has its own counter');
    assert.equal(send(s, 'g1', 'bob', 'b1').message.seq, 2, 'client ids are per sender');
    const retry = send(s, 'g1', 'ana', 'a1');
    assert.equal(retry.duplicate, true);
    assert.equal(retry.message.seq, 1);
    assert.equal(s.lastSeq('g1'), 2);
    assert.equal(retry.message.id, 'g1:1');
  });

  it('keeps every conversation readable after adding a partition and moves about 1/(n+1)', () => {
    const s = store({ partitions: 4 });
    for (let i = 0; i < 400; i++) send(s, `c${i}`, 'u', 'x');
    const before = Object.fromEntries(Array.from({ length: 400 }, (_, i) => [`c${i}`, s.partitionOf(`c${i}`)]));
    const r = s.addPartition('p4');
    assert.ok(r.movedPct > 10 && r.movedPct < 30, `moved ${r.movedPct}%`);
    let moved = 0;
    for (let i = 0; i < 400; i++) {
      const conv = `c${i}`;
      assert.equal(s.read(conv).messages.length, 1, `${conv} readable`);
      if (s.partitionOf(conv) !== before[conv]) {
        moved++;
        assert.equal(s.partitionOf(conv), 'p4', 'only the new partition gains conversations');
      }
    }
    assert.equal(moved, r.moved);
    // Seqs and dedupe survive the move.
    const conv = Object.keys(before).find((c) => s.partitionOf(c) === 'p4');
    assert.equal(send(s, conv, 'u', 'x').duplicate, true);
    assert.equal(send(s, conv, 'u', 'y').message.seq, 2);
  });

  it('pins a hot conversation to a partition of its own', () => {
    const s = store({ partitions: 2 });
    for (let i = 0; i < 5; i++) send(s, 'hot', 'u', `m${i}`);
    const r = s.pin('hot', 'p-hot');
    assert.deepEqual(r, { from: r.from, to: 'p-hot', messages: 5 });
    assert.equal(s.partitionOf('hot'), 'p-hot');
    assert.equal(send(s, 'hot', 'u', 'm5').message.seq, 6);
    assert.equal(s.appendsByPartition()['p-hot'], 1);
    assert.equal(s.read('hot').messages.length, 6);
    // A later rebalance leaves pinned conversations alone.
    s.addPartition('p9');
    assert.equal(s.partitionOf('hot'), 'p-hot');
  });

  it('anomaly: a follower read right after a write misses the writer\'s own message', () => {
    const s = store({ partitions: 1 });
    send(s, 'g1', 'ana', 'a1');
    s.replicate();
    const own = send(s, 'g1', 'ana', 'a2').message;
    const stale = s.read('g1', { replica: 'follower' });
    assert.equal(stale.lastSeq, 1);
    assert.ok(!stale.messages.some((m) => m.seq === own.seq));
    assert.equal(s.replicationLag('p0'), 1);
  });

  it('read-your-writes: a follower behind the caller\'s token sends the read to the leader', () => {
    const s = store({ partitions: 1 });
    send(s, 'g1', 'ana', 'a1');
    const own = send(s, 'g1', 'ana', 'a2').message;
    const r = s.read('g1', { replica: 'follower', minSeq: own.seq });
    assert.equal(r.servedBy, 'p0/r0');
    assert.equal(r.lastSeq, 2);
    s.replicate();
    assert.equal(s.read('g1', { replica: 'follower', minSeq: own.seq }).servedBy, 'p0/r2', 'caught-up followers serve it');
  });

  it('fails over to the sync follower without losing acknowledged messages and fences the old leader', () => {
    const s = store({ partitions: 1 });
    for (let i = 1; i <= 3; i++) send(s, 'g1', 'ana', `a${i}`);
    const old = s.leaderHandle('p0');
    assert.deepEqual(s.failover('p0'), { epoch: 2, leader: 'p0/r1' });
    assert.equal(s.lastSeq('g1'), 3);
    assert.throws(() => old.append('g1', 'bob', { body: 'zombie', clientMsgId: 'z' }), StaleEpochError);
    assert.equal(send(s, 'g1', 'bob', 'b1').message.seq, 4);
    assert.equal(send(s, 'g1', 'ana', 'a2').duplicate, true, 'dedupe state moved with the log');
  });

  it('anomaly: without fencing a zombie leader hands out a seq the new leader also hands out', () => {
    const s = store({ partitions: 1 });
    send(s, 'g1', 'ana', 'a1');
    const zombie = s.leaderHandle('p0');
    s.failover('p0');
    const z = zombie.append('g1', 'bob', { body: 'old', clientMsgId: 'z' }, { unfenced: true }).message;
    const n = send(s, 'g1', 'cara', 'c1').message;
    assert.equal(z.seq, 2);
    assert.equal(n.seq, 2);
    assert.notEqual(z.body, n.body);
  });

  it('refuses writes without a quorum and rebuilds a recovered replica from the log', () => {
    const s = store({ partitions: 1 });
    send(s, 'g1', 'ana', 'a1');
    const zombie = s.leaderHandle('p0');
    s.failover('p0');
    zombie.append('g1', 'bob', { body: 'old', clientMsgId: 'z' }, { unfenced: true });
    s.failover('p0');
    assert.throws(() => send(s, 'g1', 'ana', 'a2'), { status: 503 });
    s.recover('p0');
    assert.equal(send(s, 'g1', 'ana', 'a2').message.seq, 2);
    s.failover('p0');
    s.failover('p0');
    s.recover('p0');
    // Whichever replica leads now, the zombie's write is gone.
    assert.deepEqual(s.read('g1').messages.map((m) => m.body), ['body a1', 'body a2']);
  });

  it('rejects fewer than two replicas', () => {
    assert.throws(() => store({ replicas: 1 }), RangeError);
  });
});
