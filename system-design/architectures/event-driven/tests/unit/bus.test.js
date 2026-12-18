/**
 * The log: partitions, offsets, retention, consumer groups, rebalances,
 * fencing, lag and replay.
 *
 * @author Animesh Kumar Dubey
 */

import assert from 'node:assert/strict';
import { test } from 'node:test';
import { EventBus, hashKey, partitionFor, UnknownTopicError } from '../../src/bus.js';
import { SimClock } from '../../src/clock.js';
import { busWorld } from '../helpers.js';

test('hashKey is stable and partitionFor stays in range', () => {
  assert.equal(hashKey('ord-000001'), hashKey('ord-000001'));
  assert.notEqual(hashKey('ord-000001'), hashKey('ord-000002'));
  for (let i = 0; i < 1000; i++) {
    const p = partitionFor(`k-${i}`, 8);
    assert.ok(Number.isInteger(p) && p >= 0 && p < 8);
  }
});

test('keys spread evenly over partitions', () => {
  const counts = new Array(8).fill(0);
  for (let i = 0; i < 16_000; i++) counts[partitionFor(`ord-${i}`, 8)]++;
  for (const c of counts) assert.ok(c > 1800 && c < 2200, `partition got ${c} of 16000`);
});

test('records of one key go to one partition with increasing offsets', () => {
  const bus = new EventBus({ clock: new SimClock() });
  bus.createTopic('orders', 8);
  const recs = [1, 2, 3].map((i) => bus.publish('orders', 'ord-1', { i }));
  assert.equal(new Set(recs.map((r) => r.partition)).size, 1);
  assert.deepEqual(recs.map((r) => r.offset), [0, 1, 2]);
  assert.equal(bus.endOffset('orders', recs[0].partition), 3);
  assert.deepEqual(bus.read('orders', recs[0].partition, 1, 10).map((r) => r.event.i), [2, 3]);
});

test('publishing to an unknown topic throws', () => {
  const bus = new EventBus({ clock: new SimClock() });
  assert.throws(() => bus.publish('nope', 'k', {}), UnknownTopicError);
});

test('retention drops the oldest records but keeps offsets', () => {
  const bus = new EventBus({ clock: new SimClock(), retentionRecords: 3 });
  bus.createTopic('t', 1);
  for (let i = 0; i < 5; i++) bus.publish('t', 'k', { i });
  assert.equal(bus.startOffset('t', 0), 2);
  assert.equal(bus.endOffset('t', 0), 5);
  assert.deepEqual(bus.read('t', 0, 0, 10).map((r) => r.offset), [2, 3, 4]);
});

test('a group that fell behind retention loses records and counts them', () => {
  const w = busWorld({ partitions: 1, retentionRecords: 3 });
  w.consumers[0].pause();
  for (let i = 0; i < 5; i++) w.publish('k');
  w.consumers[0].resume();
  w.run(1000);
  assert.deepEqual(w.seen.map((s) => s.offset), [2, 3, 4]);
  assert.equal(w.group.stats.lostRecords, 2);
});

test('round robin assignment, and every member owns a share', () => {
  const w = busWorld({ partitions: 8, members: 3 });
  const sizes = [...w.group.members.values()].map((m) => m.assigned.length).sort();
  assert.deepEqual(sizes, [2, 3, 3]);
  const owners = new Set(w.group.owner.values());
  assert.equal(owners.size, 3);
});

test('more members than partitions leaves members idle', () => {
  const w = busWorld({ partitions: 2, members: 3 });
  const idle = [...w.group.members.values()].filter((m) => m.assigned.length === 0);
  assert.equal(idle.length, 1);
});

test('commits from an older generation are fenced', () => {
  const w = busWorld({ partitions: 2, members: 1 });
  const gen = w.consumers[0].generation;
  w.make('m-2').start(); // rebalance: generation moves on
  const ok = w.group.commit('m-1', gen, new Map([['t/0', 5]]));
  assert.equal(ok, false);
  assert.equal(w.group.stats.fenced, 1);
  assert.equal(w.group.committed.get('t/0'), undefined);
});

test('lag is appended minus committed, and goes to 0 when consumed', () => {
  const w = busWorld({ partitions: 4 });
  w.consumers[0].pause();
  for (let i = 0; i < 20; i++) w.publish(`k-${i}`);
  assert.equal(w.group.lag(), 20);
  w.consumers[0].resume();
  w.run(1000);
  assert.equal(w.group.lag(), 0);
  assert.equal(w.seen.length, 20);
});

test('seekToBeginning replays every record', () => {
  const w = busWorld({ partitions: 4 });
  for (let i = 0; i < 10; i++) w.publish(`k-${i}`);
  w.run(1000);
  w.group.seekToBeginning();
  w.run(1000);
  assert.equal(w.seen.length, 20);
});

test('addPartitions moves keys to new partitions and rebalances the group', () => {
  const bus = new EventBus({ clock: new SimClock() });
  bus.createTopic('t', 4);
  const g = bus.group('g');
  g.subscribe(['t']);
  const before = g.stats.rebalances;
  const keys = Array.from({ length: 100 }, (_, i) => `k-${i}`);
  const was = keys.map((k) => partitionFor(k, 4));
  bus.addPartitions('t', 8);
  const now = keys.map((k) => partitionFor(k, 8));
  const moved = keys.filter((_, i) => was[i] !== now[i]).length;
  assert.ok(moved > 30 && moved < 70, `${moved} of 100 keys moved`);
  assert.equal(bus.partitionCount('t'), 8);
  assert.equal(g.stats.rebalances, before + 1);
});
