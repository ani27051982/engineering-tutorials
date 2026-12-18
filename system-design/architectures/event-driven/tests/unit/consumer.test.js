/**
 * Consumers: per-partition order, at-least-once delivery after a crash,
 * retries with backoff, dead-letter topics, pause and resume.
 *
 * @author Animesh Kumar Dubey
 */

import assert from 'node:assert/strict';
import { test } from 'node:test';
import { mulberry32 } from '../../src/clock.js';
import { backoffMs, TransientError } from '../../src/consumer.js';
import { busWorld } from '../helpers.js';

test('backoff doubles, is capped, and keeps at least half the step (equal jitter)', () => {
  const rand = mulberry32(3);
  const o = { baseMs: 50, capMs: 2000 };
  for (let attempt = 1; attempt <= 10; attempt++) {
    const step = Math.min(2000, 50 * 2 ** (attempt - 1));
    for (let i = 0; i < 50; i++) {
      const b = backoffMs(attempt, o, rand);
      assert.ok(b >= step / 2 && b <= step, `attempt ${attempt}: ${b}`);
    }
  }
  assert.equal(backoffMs(1, o, () => 0), 25);
  assert.equal(backoffMs(20, o, () => 1), 2000);
});

test('one key is handled in publish order, even with several members', () => {
  const w = busWorld({ partitions: 8, members: 3 });
  for (let i = 0; i < 300; i++) w.publish(`k-${i % 10}`);
  w.run(1000);
  assert.equal(w.seen.length, 300);
  const last = new Map();
  for (const s of w.seen) {
    assert.ok((last.get(s.key) ?? 0) < s.seq, `key ${s.key} went backwards`);
    last.set(s.key, s.seq);
  }
});

test('a crash after the effects but before the commit delivers the batch again', () => {
  const w = busWorld({ partitions: 2, members: 2, sessionTimeoutMs: 1000 });
  w.consumers[0].crash({ afterEffects: true });
  for (let i = 0; i < 20; i++) w.publish(`k-${i}`);
  w.run(5000);
  const ids = w.seen.map((s) => s.id);
  const unique = new Set(ids);
  assert.equal(unique.size, 20, 'nothing lost');
  assert.ok(ids.length > 20, 'some records delivered twice');
  assert.ok(w.seen.filter((s) => s.by === 'm-2').length >= 20 - w.seen.filter((s) => s.by === 'm-1').length);
  assert.equal(w.group.members.size, 1, 'the dead member left after the session timeout');
  assert.equal(w.group.lag(), 0);
});

test('a transient error is retried with backoff until it works, and never dead-lettered', () => {
  let failures = 3;
  const w = busWorld({
    partitions: 1, retry: { baseMs: 10, capMs: 100, maxAttempts: 2 },
    handle: (e) => {
      if (e.data.seq === 1 && failures-- > 0) throw new TransientError('down');
    },
  });
  w.publish('a');
  w.publish('a');
  w.run(5000);
  assert.deepEqual(w.seen.map((s) => s.seq), [1, 2]);
  assert.equal(w.consumers[0].stats.retries, 3);
  assert.equal(w.consumers[0].stats.deadLettered, 0);
  assert.ok(w.clock.now() > 0);
});

test('a poison record goes to the dead-letter topic after maxAttempts and the partition moves on', () => {
  const w = busWorld({
    partitions: 1, retry: { baseMs: 10, capMs: 100, maxAttempts: 3 },
    handle: (e) => {
      if (e.data.poison) throw new Error('cannot parse');
    },
  });
  w.publish('a');
  w.publish('b', { poison: true });
  w.publish('c');
  w.run(5000);
  assert.deepEqual(w.seen.map((s) => s.key), ['a', 'c']);
  const dlq = w.bus.read('t.dlq', 0, 0, 10);
  assert.equal(dlq.length, 1);
  assert.equal(dlq[0].event.type, 'DeadLetter');
  assert.equal(dlq[0].event.data.attempts, 3);
  assert.equal(dlq[0].event.data.event.key, 'b');
  assert.equal(w.group.lag(), 0);
});

test('without a dead-letter topic one poison record blocks its partition', () => {
  const w = busWorld({ partitions: 1, dlq: false, retry: { baseMs: 10, capMs: 100, maxAttempts: 3 }, handle: (e) => {
    if (e.data.poison) throw new Error('cannot parse');
  } });
  w.publish('b', { poison: true });
  for (let i = 0; i < 5; i++) w.publish(`k-${i}`);
  w.run(10_000);
  assert.equal(w.seen.length, 0);
  assert.equal(w.group.lag(), 6);
});

test('pause lets lag grow; resume catches up', () => {
  const w = busWorld({ partitions: 2, members: 1 });
  w.consumers[0].pause();
  for (let i = 0; i < 50; i++) w.publish(`k-${i}`);
  w.run(1000);
  assert.equal(w.group.lag(), 50);
  w.consumers[0].resume();
  w.run(1000);
  assert.equal(w.group.lag(), 0);
});

test('a slow consumer is busy for its cost per record', () => {
  const w = busWorld({ partitions: 1, costOf: () => 10, batchOverheadMs: 2, maxBatch: 5 });
  for (let i = 0; i < 10; i++) w.publish('k');
  w.run(1000);
  assert.equal(w.consumers[0].stats.busyMs, 2 * (5 * 10 + 2));
});
