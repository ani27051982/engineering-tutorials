/**
 * Unit tests for view counting: dedupe, eventual vs strong counts, the
 * lost-update anomaly a read-modify-write counter allows, hot-key fanout,
 * and moving sub-counters to a new node; plus the hash ring.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { ManualClock } from '../../src/clock.js';
import { HashRing } from '../../src/partition.js';
import { ViewCounter } from '../../src/views.js';

const view = (eventId, userId, watchMs = 40_000, videoId = 'v1') => ({ eventId, videoId, userId, watchMs, durationMs: 600_000 });

describe('ViewCounter', () => {
  it('counts a user once per window, ignores redelivered events and too-short plays', () => {
    const clock = new ManualClock(0);
    const vc = new ViewCounter({ clock, dedupeWindowMs: 3_600_000 });
    assert.equal(vc.record(view('e1', 'u1')).reason, 'counted');
    assert.equal(vc.record(view('e1', 'u1')).reason, 'duplicate_event');
    assert.equal(vc.record(view('e2', 'u1')).reason, 'repeat');
    assert.equal(vc.record(view('e3', 'u2', 29_999)).reason, 'too_short');
    clock.advance(3_600_000);
    assert.equal(vc.record(view('e4', 'u1')).reason, 'counted', 'a new window');
    assert.deepEqual({ ...vc.stats, lagSamplesMs: undefined }, { received: 5, counted: 2, repeat: 1, duplicateEvent: 1, tooShort: 1, aggregations: 0, lagSamplesMs: undefined });
  });

  it('a short video needs only half its length to count', () => {
    const vc = new ViewCounter({ clock: new ManualClock(0) });
    assert.equal(vc.record({ eventId: 'e1', videoId: 's', userId: 'u1', watchMs: 7_000, durationMs: 14_000 }).counted, true);
    assert.equal(vc.record({ eventId: 'e2', videoId: 's', userId: 'u2', watchMs: 6_999, durationMs: 14_000 }).counted, false);
  });

  it('watch time adds up even for repeats and short plays', () => {
    const vc = new ViewCounter({ clock: new ManualClock(0) });
    vc.record(view('e1', 'u1', 40_000));
    vc.record(view('e2', 'u1', 50_000));
    vc.record(view('e3', 'u2', 5_000));
    vc.aggregate();
    assert.deepEqual(vc.count('v1'), { views: 1, watchMs: 95_000, updatedAt: 0 });
  });

  it('the page count is eventually consistent; exactCount reads every sub-counter', () => {
    const clock = new ManualClock(0);
    const vc = new ViewCounter({ clock, fanout: 4, hot: null });
    for (let i = 0; i < 10; i++) vc.record(view(`e${i}`, `u${i}`));
    assert.equal(vc.count('v1').views, 0, 'stale until the aggregation runs');
    const exact = vc.exactCount('v1');
    assert.equal(exact.views, 10);
    assert.equal(exact.nodeReads, 4, 'one read per sub-counter');
    clock.advance(5000);
    const agg = vc.aggregate();
    assert.equal(agg.views, 10);
    assert.equal(agg.maxLagMs, 5000);
    assert.equal(vc.count('v1').views, 10);
    assert.equal(vc.pendingViews(), 0);
    assert.equal(vc.oldestPendingMs(), 0);
  });

  it('anomaly: a read-modify-write counter loses updates that delta increments keep', () => {
    // Two app servers record a view of v1 at the same moment.
    const naive = new Map([['v1', 10]]);
    const a = naive.get('v1');
    const b = naive.get('v1');
    naive.set('v1', a + 1);
    naive.set('v1', b + 1);
    assert.equal(naive.get('v1'), 11, 'one of the two views is lost');

    const vc = new ViewCounter({ clock: new ManualClock(0) });
    vc.record(view('e1', 'u1'));
    vc.record(view('e2', 'u2'));
    vc.aggregate();
    assert.equal(vc.count('v1').views, 2, 'deltas commute: none is lost');
  });

  it('a hot video gets more sub-counters, which spreads its writes over nodes', () => {
    const run = (hot) => {
      const vc = new ViewCounter({ clock: new ManualClock(0), nodes: ['a', 'b', 'c', 'd'], hot });
      for (let i = 0; i < 1000; i++) vc.record(view(`e${i}`, `u${i}`));
      vc.aggregate();
      return { vc, writes: Object.values(vc.nodeStats()).map((n) => n.writes) };
    };
    const cold = run(null);
    assert.deepEqual(cold.writes.filter((w) => w > 0), [1000], 'one node takes every write');
    const hot = run({ threshold: 50, windowMs: 1000, fanout: 8 });
    assert.equal(hot.vc.fanoutOf('v1'), 8);
    assert.ok(Math.max(...hot.writes) < 600, String(hot.writes));
    assert.equal(hot.vc.count('v1').views, 1000, 'nothing lost across sub-counters');
  });

  it('adding a counter node moves only the keys it now owns and loses nothing', () => {
    const vc = new ViewCounter({ clock: new ManualClock(0), nodes: ['a', 'b', 'c', 'd'], hot: null });
    for (let i = 0; i < 2000; i++) vc.record(view(`e${i}`, `u${i}`, 40_000, `v${i % 500}`));
    const moved = vc.addNode('e');
    assert.equal(moved.total, 500);
    assert.ok(moved.moved > 50 && moved.moved < 175, String(moved.moved)); // about 1/5
    vc.aggregate();
    let total = 0;
    for (let i = 0; i < 500; i++) total += vc.count(`v${i}`).views;
    assert.equal(total, 2000);
    assert.deepEqual(vc.addNode('e'), { moved: 0, total: 0 });
  });

  it('dedupe memory is bounded', () => {
    const vc = new ViewCounter({ clock: new ManualClock(0), dedupeCapacity: 100 });
    for (let i = 0; i < 1000; i++) vc.record(view(`e${i}`, `u${i}`));
    assert.equal(vc.seenEvents.size, 100);
    assert.equal(vc.lastCounted.size, 100);
  });

  it('validates its input', () => {
    const vc = new ViewCounter({ clock: new ManualClock(0) });
    assert.throws(() => vc.record({ eventId: 1, videoId: 'v', userId: 'u', watchMs: 1 }), TypeError);
    assert.throws(() => vc.record({ eventId: 'e', videoId: 'v', userId: 'u', watchMs: -1 }), RangeError);
  });
});

describe('HashRing', () => {
  it('is deterministic and spreads keys roughly evenly with virtual nodes', () => {
    const ring = new HashRing({ nodes: ['n0', 'n1', 'n2', 'n3'], vnodes: 128 });
    const counts = { n0: 0, n1: 0, n2: 0, n3: 0 };
    for (let i = 0; i < 20_000; i++) counts[ring.owner(`key-${i}`)]++;
    for (const c of Object.values(counts)) assert.ok(c > 3500 && c < 6500, JSON.stringify(counts));
    assert.equal(new HashRing({ nodes: ['n3', 'n2', 'n1', 'n0'], vnodes: 128 }).owner('key-7'), ring.owner('key-7'), 'insertion order does not matter');
  });

  it('adding a node moves about 1/(N+1) of the keys, all of them to the new node', () => {
    const ring = new HashRing({ nodes: ['n0', 'n1', 'n2', 'n3'], vnodes: 128 });
    const before = Array.from({ length: 10_000 }, (_, i) => ring.owner(`k${i}`));
    ring.addNode('n4');
    let moved = 0;
    for (let i = 0; i < 10_000; i++) {
      const now = ring.owner(`k${i}`);
      if (now !== before[i]) {
        moved++;
        assert.equal(now, 'n4');
      }
    }
    assert.ok(moved > 1200 && moved < 2800, String(moved));
    ring.removeNode('n4');
    assert.equal(ring.owner('k1'), before[1]);
    assert.deepEqual(ring.nodes(), ['n0', 'n1', 'n2', 'n3']);
    assert.throws(() => new HashRing().owner('x'));
    assert.throws(() => new HashRing({ vnodes: 0 }), RangeError);
  });
});
