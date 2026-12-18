/**
 * Broker and consumer groups: partitioning, offsets, assignment, fencing.
 *
 * Author: Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { Broker, ConsumerGroup, hashKey, partitionFor, UnknownTopicError } from '../../src/broker.js';
import { SimClock } from '../../src/clock.js';
import { PartitionWorker } from '../../src/consumer.js';

describe('broker', () => {
  it('hashes keys deterministically and spreads them over partitions', () => {
    assert.equal(hashKey('ord-1'), hashKey('ord-1'));
    assert.notEqual(hashKey('ord-1'), hashKey('ord-2'));
    const counts = new Array(8).fill(0);
    for (let i = 0; i < 8_000; i++) counts[partitionFor(`ord-${i}`, 8)]++;
    for (const c of counts) assert.ok(c > 850 && c < 1150, `even spread, got ${counts}`);
  });

  it('appends records with increasing offsets per partition, same key same partition', () => {
    const b = new Broker({ clock: new SimClock() });
    b.createTopic('t', 4);
    const a = b.publish('t', 'k', { n: 1 });
    const c = b.publish('t', 'k', { n: 2 });
    assert.equal(a.partition, c.partition);
    assert.equal(c.offset, a.offset + 1);
    assert.deepEqual(b.read('t', a.partition, a.offset).value, { n: 1 });
    assert.equal(b.endOffset('t', a.partition), 2);
    assert.equal(b.size('t'), 2);
    assert.throws(() => b.publish('nope', 'k', {}), UnknownTopicError);
  });

  it('assigns partitions round-robin and rebalances on join and leave', () => {
    const b = new Broker({ clock: new SimClock() });
    b.createTopic('t', 4);
    const g = new ConsumerGroup(b, 'g', 't');
    const seen = {};
    g.join('a', (parts) => (seen.a = parts));
    assert.deepEqual(seen.a, [0, 1, 2, 3]);
    g.join('b', (parts) => (seen.b = parts));
    assert.deepEqual(seen.a, [0, 2]);
    assert.deepEqual(seen.b, [1, 3]);
    g.leave('a');
    assert.deepEqual(seen.b, [0, 1, 2, 3]);
    assert.equal(g.stats.rebalances, 3);
  });

  it('fences a commit from an older generation', () => {
    const b = new Broker({ clock: new SimClock() });
    b.createTopic('t', 1);
    const g = new ConsumerGroup(b, 'g', 't');
    let gen = 0;
    g.join('a', (_p, generation) => (gen = generation));
    const old = gen;
    g.join('b', () => {});
    assert.equal(g.commit(old, 0, 5), false, 'a zombie member cannot move the offset');
    assert.equal(g.stats.fenced, 1);
  });
});

describe('partition worker', () => {
  const setup = (handle, o = {}) => {
    const clock = new SimClock();
    const broker = new Broker({ clock });
    broker.createTopic('t', 1);
    const group = new ConsumerGroup(broker, 'g', 't');
    let w;
    group.join('m', (parts, generation) => {
      w = new PartitionWorker({ broker, group, partition: 0, generation, clock, handle, ...o });
      w.start();
    });
    return { clock, broker, group, worker: () => w };
  };

  it('handles one record at a time, in offset order, async or sync', () => {
    const order = [];
    const { clock, broker } = setup((rec, done) => {
      order.push(rec.value.n);
      if (rec.value.n % 2) clock.after(10, done);
      else done();
    });
    for (let n = 1; n <= 5; n++) broker.publish('t', 'k', { n });
    clock.run();
    assert.deepEqual(order, [1, 2, 3, 4, 5]);
  });

  it('waits for not-before (the retry tier delay) and for the gate', () => {
    let open = false;
    const at = [];
    const { clock, broker, worker } = setup((rec, done) => {
      at.push(clock.now());
      done();
    }, { gate: () => open });
    broker.publish('t', 'k', { n: 1 }, { 'not-before': 5_000 });
    clock.run(10_000);
    assert.deepEqual(at, [], 'the gate is closed');
    open = true;
    worker().wake();
    clock.run(20_000);
    assert.deepEqual(at, [10_000]);
  });

  it('a crash loses the uncommitted progress: the next owner reads those records again', () => {
    const handled = [];
    const { clock, broker, group, worker } = setup((rec, done) => {
      handled.push(rec.value.n);
      done();
    }, { commitEvery: 3 });
    for (let n = 1; n <= 5; n++) broker.publish('t', 'k', { n });
    clock.run();
    assert.equal(group.position(0), 3, 'committed after 3, not after 5');
    worker().crash();
    const again = [];
    group.leave('m');
    group.join('n', (parts, generation) => {
      new PartitionWorker({ broker, group, partition: 0, generation, clock, handle: (rec, done) => { again.push(rec.value.n); done(); } }).start();
    });
    clock.run();
    assert.deepEqual(again, [4, 5]);
  });
});
