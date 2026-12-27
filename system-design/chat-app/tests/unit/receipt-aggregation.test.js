/**
 * Unit tests for read-receipt aggregation in large groups.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { ManualClock } from '../../src/clock.js';
import { Fenwick, ReadAggregator } from '../../src/receipt-aggregation.js';

describe('Fenwick', () => {
  it('answers prefix sums and keeps them when it grows', () => {
    const f = new Fenwick(4);
    f.add(1, 5);
    f.add(3, 2);
    assert.equal(f.prefix(2), 5);
    assert.equal(f.prefix(4), 7);
    f.add(40, 1); // beyond capacity: grows
    assert.ok(f.size >= 40);
    assert.equal(f.prefix(3), 7);
    assert.equal(f.prefix(64), 8);
  });
});

describe('ReadAggregator', () => {
  it('counts members whose watermark reached a seq', () => {
    const agg = new ReadAggregator({ clock: new ManualClock(0) });
    agg.track('big', ['a', 'b', 'c', 'd']);
    agg.markRead('big', 'a', 3);
    agg.markRead('big', 'b', 1);
    assert.equal(agg.readCount('big', 1), 2);
    assert.equal(agg.readCount('big', 2), 1);
    assert.equal(agg.readCount('big', 4), 0);
    assert.equal(agg.markRead('big', 'a', 2), false, 'watermarks never move back');
    assert.equal(agg.readCount('big', 3), 1);
    assert.equal(agg.markRead('big', 'zed', 9), false, 'non-members are ignored');
  });

  it('coalesces many reads into one event per conversation per interval', () => {
    const clock = new ManualClock(0);
    const agg = new ReadAggregator({ clock, flushIntervalMs: 1000 });
    agg.track('big', Array.from({ length: 100 }, (_, i) => `m${i}`));
    for (let i = 0; i < 100; i++) agg.markRead('big', `m${i}`, i < 50 ? 2 : 1);
    assert.deepEqual(agg.maybeFlush(), [], 'not due yet');
    clock.advance(1000);
    assert.deepEqual(agg.maybeFlush(), [{ conversationId: 'big', counts: [{ seq: 1, readBy: 100 }, { seq: 2, readBy: 50 }] }]);
    clock.advance(1000);
    assert.deepEqual(agg.maybeFlush(), [], 'nothing changed: no event');
    assert.deepEqual(agg.stats, { updates: 100, flushes: 2, events: 1 });
  });

  it('caps every event and sends the newest seqs first', () => {
    const agg = new ReadAggregator({ clock: new ManualClock(0), maxSeqsPerEvent: 3 });
    agg.track('big', ['a', 'b']);
    agg.markRead('big', 'a', 10);
    assert.deepEqual(agg.flush().map((e) => e.counts.map((c) => c.seq)), [[8, 9, 10], [5, 6, 7], [2, 3, 4], [1]]);
  });
});
