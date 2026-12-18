/**
 * Backoff with jitter and the token bucket that rate-limits a redrive.
 *
 * Author: Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { backoffMs, TokenBucket } from '../../src/backoff.js';
import { mulberry32, SimClock } from '../../src/clock.js';

const policy = { baseMs: 100, capMs: 10_000 };

describe('backoffMs', () => {
  it('no jitter: doubles from the base up to the cap', () => {
    const d = [1, 2, 3, 4, 8, 20].map((a) => backoffMs(a, { ...policy, jitter: 'none' }, () => 0.5));
    assert.deepEqual(d, [100, 200, 400, 800, 10_000, 10_000]);
  });

  it('full jitter: uniform in [0, step], so two clients rarely pick the same moment', () => {
    const rand = mulberry32(1);
    const xs = Array.from({ length: 1000 }, () => backoffMs(4, { ...policy, jitter: 'full' }, rand));
    assert.ok(xs.every((x) => x >= 0 && x < 800));
    assert.ok(new Set(xs.map((x) => Math.floor(x / 10))).size > 70, 'spread over the whole range');
  });

  it('equal jitter keeps at least half the step; decorrelated stays within the cap', () => {
    const rand = mulberry32(2);
    for (let i = 0; i < 500; i++) {
      const e = backoffMs(3, { ...policy, jitter: 'equal' }, rand);
      assert.ok(e >= 200 && e < 400);
    }
    let prev = 100;
    for (let a = 1; a < 50; a++) {
      prev = backoffMs(a, { ...policy, jitter: 'decorrelated' }, rand, prev);
      assert.ok(prev >= 100 && prev <= 10_000);
    }
  });

  it('is deterministic with a seeded random source and rejects bad input', () => {
    const a = backoffMs(5, policy, mulberry32(9));
    assert.equal(backoffMs(5, policy, mulberry32(9)), a);
    assert.throws(() => backoffMs(0, policy, Math.random), RangeError);
    assert.throws(() => backoffMs(1, { ...policy, jitter: 'wild' }, Math.random), RangeError);
  });
});

describe('TokenBucket', () => {
  it('spaces work at the rate: 101 takes at 50/s finish at 2 s', () => {
    const clock = new SimClock();
    const b = new TokenBucket(clock, 50);
    const at = [];
    for (let i = 0; i < 101; i++) b.take(() => at.push(clock.now()));
    clock.run();
    assert.equal(at[0], 0);
    assert.equal(at[1], 20);
    assert.equal(at[100], 2_000);
  });

  it('a burst lets that many through at once; Infinity runs everything now', () => {
    const clock = new SimClock();
    const b = new TokenBucket(clock, 10, 5);
    let now = 0;
    for (let i = 0; i < 7; i++) if (b.take(() => {})) now++;
    assert.equal(now, 5);
    const inf = new TokenBucket(clock, Infinity);
    assert.equal(inf.take(() => {}), true);
    assert.throws(() => new TokenBucket(clock, 0), RangeError);
  });
});
