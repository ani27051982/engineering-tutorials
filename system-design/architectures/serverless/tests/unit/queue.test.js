/**
 * The partitioned queue and its poller: routing, lanes, rebalancing,
 * visibility timeouts, partial batch failures, per-key order.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { mulberry32, SimClock } from '../../src/clock.js';
import { assignLanes, EventSourceMapping, MessageQueue, partitionFor } from '../../src/queue.js';
import { fixedFn, simPlatform } from '../helpers.js';

describe('routing and lane assignment', () => {
  it('sends every message of a key to the same partition, with a per-key sequence', () => {
    const q = new MessageQueue({ name: 'q', clock: new SimClock(), partitions: 8 });
    const a = q.send('cust-1', {});
    const b = q.send('cust-1', {});
    assert.equal(a.partition, b.partition);
    assert.equal(a.partition, partitionFor('cust-1', 8));
    assert.deepEqual([a.seq, b.seq], [1, 2]);
  });

  it('spreads keys evenly over partitions', () => {
    const counts = new Array(8).fill(0);
    for (let i = 0; i < 8000; i++) counts[partitionFor(`k-${i}`, 8)]++;
    assert.ok(Math.max(...counts) / 1000 < 1.1);
  });

  it('balances lanes so no consumer has more than one lane above another', () => {
    for (const n of [1, 3, 5, 7, 10, 32, 40]) {
      const { counts } = assignLanes(32, n, 'sticky', assignLanes(32, 4).owner);
      assert.ok(Math.max(...counts) - Math.min(...counts) <= 1, `${n} consumers: ${counts}`);
    }
  });

  it('sticky assignment moves only the lanes it must; modulo reshuffles', () => {
    const prev = assignLanes(32, 8).owner;
    assert.equal(assignLanes(32, 10, 'sticky', prev).moved, 6);
    assert.equal(assignLanes(32, 10, 'modulo', prev).moved, 24);
  });
});

describe('unordered queue', () => {
  it('redelivers a message whose visibility timeout ends before it is deleted', () => {
    const clock = new SimClock();
    const q = new MessageQueue({ name: 'q', clock, visibilityTimeoutMs: 1000, maxReceives: 5 });
    q.send('k', { n: 1 });
    const [m] = q.receive(10);
    assert.equal(q.receive(10).length, 0, 'invisible while in flight');
    clock.run(1001);
    const again = q.receive(10);
    assert.equal(again[0].id, m.id);
    assert.equal(q.stats.redeliveries, 1);
  });

  it('moves a message to the DLQ after maxReceives failed deliveries', () => {
    const clock = new SimClock();
    const q = new MessageQueue({ name: 'q', clock, visibilityTimeoutMs: 1000, maxReceives: 3 });
    q.send('k', {});
    for (let i = 0; i < 3; i++) {
      const b = q.receive(1);
      q.complete(b, { failed: 'all', retryDelayMs: 10 });
      clock.run(clock.now() + 20);
    }
    assert.equal(q.receive(1).length, 0);
    assert.equal(q.dlq.size, 1);
    assert.equal(q.depth, 0);
  });

  it('deletes the successful records of a batch and retries only the failed ones', () => {
    const clock = new SimClock();
    const q = new MessageQueue({ name: 'q', clock });
    for (let i = 0; i < 5; i++) q.send(`k-${i}`, { i });
    const b = q.receive(5);
    q.complete(b, { failed: new Set([b[2].id]), retryDelayMs: 100 });
    clock.run(200);
    const again = q.receive(5);
    assert.deepEqual(again.map((m) => m.body.i), [2]);
  });
});

describe('ordered queue', () => {
  it('gives one batch at a time per lane, and holds the lane while a failed head is retried', () => {
    const clock = new SimClock();
    const q = new MessageQueue({ name: 'q', clock, partitions: 1, ordered: true, maxReceives: 5 });
    for (let i = 0; i < 4; i++) q.send('k', { i });
    const b = q.receive(2, 0);
    assert.deepEqual(b.map((m) => m.seq), [1, 2]);
    assert.equal(q.receive(2, 0).length, 0, 'lane busy');
    q.complete(b, { failed: new Set([b[1].id]), retryDelayMs: 50 });
    assert.equal(q.receive(2, 0).length, 0, 'the lane waits for the retry');
    clock.run(100);
    assert.deepEqual(q.receive(4, 0).map((m) => m.seq), [2, 3, 4]);
  });

  it('dead-letters a poison head after maxReceives failures so the lane moves on', () => {
    const clock = new SimClock();
    const q = new MessageQueue({ name: 'q', clock, partitions: 1, ordered: true, maxReceives: 2 });
    q.send('k', { poison: true });
    q.send('k', { ok: true });
    for (let i = 0; i < 2; i++) {
      const b = q.receive(1, 0);
      q.complete(b, { failed: 'all', retryDelayMs: 10 });
      clock.run(clock.now() + 20);
    }
    assert.equal(q.dlq.size, 1);
    assert.deepEqual(q.receive(1, 0).map((m) => m.body), [{ ok: true }]);
  });
});

describe('event source mapping', () => {
  const world = (ordered, handler) => {
    const w = simPlatform();
    w.platform.register(fixedFn('apply', { handler }));
    const q = new MessageQueue({ name: 'q', clock: w.clock, partitions: 2, ordered, lanesPerPartition: 2, visibilityTimeoutMs: 30_000, maxReceives: 5 });
    const esm = new EventSourceMapping({ queue: q, platform: w.platform, functionName: 'apply', clock: w.clock, batchSize: 5, maxConcurrency: 4, retryDelayMs: 100 });
    return { ...w, q, esm };
  };

  it('keeps per-key order in ordered mode even with failures and concurrency', () => {
    const fail = mulberry32(5);
    const seen = new Map();
    const w = world(true, (e) => {
      if (fail() < 0.2) throw new Error('blip');
      for (const r of e.Records) seen.set(r.key, [...(seen.get(r.key) ?? []), r.seq]);
    });
    w.esm.start();
    const rand = mulberry32(6);
    for (let i = 0; i < 400; i++) w.clock.after(i, () => w.q.send(`k-${Math.floor(rand() * 10)}`, {}));
    w.run(120_000);
    assert.equal(w.q.stats.deleted, 400);
    for (const [k, seqs] of seen) {
      const firstSeen = seqs.filter((s, i) => seqs.indexOf(s) === i);
      assert.deepEqual(firstSeen, [...firstSeen].sort((a, b) => a - b), k);
    }
  });

  it('never runs more batches at once than its concurrency, and rebalances lanes on a change', () => {
    const w = world(true, () => {});
    w.esm.start();
    for (let i = 0; i < 200; i++) w.q.send(`k-${i}`, {});
    w.run(60_000);
    assert.ok(w.platform.stats('apply').peakConcurrency <= 4);
    const r = w.esm.setConcurrency(2);
    assert.deepEqual(r.counts, [2, 2]);
  });

  it('reports partial batch failures: only failed records come back', () => {
    const calls = [];
    const w = world(false, (e) => {
      calls.push(e.Records.length);
      return { batchItemFailures: calls.length === 1 ? [{ itemIdentifier: e.Records[0].messageId }] : [] };
    });
    for (let i = 0; i < 5; i++) w.q.send(`k-${i}`, {});
    w.esm.start();
    w.run(60_000);
    assert.deepEqual(calls, [5, 1]);
    assert.equal(w.q.stats.deleted, 5);
  });
});
