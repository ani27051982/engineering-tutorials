/**
 * Unit tests for presence at scale: lazy subscriptions, heartbeat
 * coalescing, the grace period, and reconnect backoff with jitter.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { backoffDelay } from '../../src/backoff.js';
import { ManualClock } from '../../src/clock.js';
import { HeartbeatCoalescer, LazyPresence, applyBatch } from '../../src/presence-scale.js';
import { PresenceTracker } from '../../src/presence.js';
import { mulberry32 } from '../../src/simulation.js';

describe('LazyPresence', () => {
  it('notifies only devices that currently show the user', () => {
    const p = new LazyPresence({ maxPerWatcher: 2 });
    assert.deepEqual(p.subscribe('bob/phone', ['ana', 'cara', 'dan']), ['ana', 'cara'], 'capped');
    p.subscribe('eve/phone', ['ana']);
    assert.deepEqual(p.publish('ana'), ['bob/phone', 'eve/phone']);
    p.subscribe('bob/phone', ['dan']); // the screen changed
    assert.deepEqual(p.publish('ana'), ['eve/phone']);
    assert.deepEqual(p.publish('dan'), ['bob/phone']);
    p.unsubscribe('eve/phone');
    assert.equal(p.watcherCount('ana'), 0);
    assert.deepEqual(p.stats, { subscribeCalls: 3, lookups: 4, notifications: 4 });
  });
});

describe('HeartbeatCoalescer', () => {
  it('turns many pings into one batch per flush, once per device', () => {
    const c = new HeartbeatCoalescer('g0');
    c.beat('ana', 'phone');
    c.beat('ana', 'phone');
    c.beat('bob', 'phone');
    assert.deepEqual(c.flush(), { gateway: 'g0', entries: [{ user: 'ana', device: 'phone' }, { user: 'bob', device: 'phone' }] });
    assert.equal(c.flush(), null, 'empty batches are not sent');
    assert.deepEqual(c.stats, { beats: 3, batches: 1, entries: 2 });
  });

  it('feeds a batch into the presence tracker', () => {
    const tracker = new PresenceTracker({ clock: new ManualClock(0) });
    assert.deepEqual(applyBatch(tracker, { entries: [{ user: 'ana', device: 'phone' }, { user: 'ana', device: 'laptop' }] }), ['ana']);
    assert.deepEqual(applyBatch(tracker, null), []);
    assert.equal(tracker.status('ana').devices, 2);
  });

  it('a grace period longer than the reconnect hides a gateway restart; a short one flips everyone', () => {
    const run = (timeoutMs) => {
      const clock = new ManualClock(0);
      const tracker = new PresenceTracker({ clock, timeoutMs });
      const batch = { entries: ['a', 'b', 'c'].map((user) => ({ user, device: 'phone' })) };
      applyBatch(tracker, batch);
      clock.set(6000); // the gateway died at 0; everyone is back on another one at 6 s
      const offline = tracker.sweep();
      applyBatch(tracker, batch);
      return offline.length;
    };
    assert.equal(run(30_000), 0);
    assert.equal(run(5_000), 3);
  });
});

describe('backoffDelay', () => {
  it('without jitter every client waits the same, capped exponential delay', () => {
    assert.deepEqual([0, 1, 2, 3, 4, 5].map((a) => backoffDelay(a, { baseMs: 2000, capMs: 30_000, jitter: 'none' })), [2000, 4000, 8000, 16_000, 30_000, 30_000]);
  });

  it('full jitter spreads clients over [0, backoff)', () => {
    const rand = mulberry32(1);
    const delays = Array.from({ length: 1000 }, () => backoffDelay(0, { baseMs: 2000, jitter: 'full' }, rand));
    assert.ok(delays.every((d) => d >= 0 && d < 2000));
    const firstHalf = delays.filter((d) => d < 1000).length;
    assert.ok(firstHalf > 400 && firstHalf < 600, `roughly uniform (${firstHalf})`);
    const equal = backoffDelay(1, { baseMs: 2000, jitter: 'equal' }, () => 0.5);
    assert.equal(equal, 3000);
  });

  it('rejects bad input', () => {
    assert.throws(() => backoffDelay(-1), RangeError);
    assert.throws(() => backoffDelay(0, { jitter: 'some' }), RangeError);
  });
});
