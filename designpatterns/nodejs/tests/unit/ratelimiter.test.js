// Unit tests: microservices/ratelimiter
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { RateLimiter } from '../../microservices/ratelimiter/rate-limiter.js';

function fakeClock(start = 0) {
  let t = start;
  return { now: () => t, set: (v) => (t = v), advance: (d) => (t += d) };
}

test('burst up to capacity, then retryAfterMs', () => {
  const clock = fakeClock();
  const limiter = new RateLimiter({ capacity: 2, refillPerSecond: 1, now: clock.now });
  assert.deepEqual(limiter.tryAcquire('k'), { allowed: true, retryAfterMs: 0, remaining: 1 });
  assert.deepEqual(limiter.tryAcquire('k'), { allowed: true, retryAfterMs: 0, remaining: 0 });
  assert.deepEqual(limiter.tryAcquire('k'), { allowed: false, retryAfterMs: 1000, remaining: 0 });
  clock.set(400);
  assert.equal(limiter.tryAcquire('k').retryAfterMs, 600);
});

test('waiting exactly retryAfterMs succeeds', () => {
  const clock = fakeClock();
  const limiter = new RateLimiter({ capacity: 1, refillPerSecond: 3, now: clock.now });
  limiter.tryAcquire('k');
  const wait = limiter.tryAcquire('k').retryAfterMs;
  assert.equal(wait, 334);
  clock.advance(wait);
  assert.equal(limiter.tryAcquire('k').allowed, true);
});

test('keys do not share a bucket', () => {
  const limiter = new RateLimiter({ capacity: 1, refillPerSecond: 1, now: () => 0 });
  assert.equal(limiter.tryAcquire('a').allowed, true);
  assert.equal(limiter.tryAcquire('a').allowed, false);
  assert.equal(limiter.tryAcquire('b').allowed, true);
});

test('refill never exceeds capacity', () => {
  const clock = fakeClock();
  const limiter = new RateLimiter({ capacity: 2, refillPerSecond: 100, now: clock.now });
  limiter.tryAcquire('k');
  clock.set(3_600_000);
  assert.equal(limiter.tryAcquire('k').remaining, 1);
});

test('overrides apply to one key and only ever clamp', () => {
  const limiter = new RateLimiter({ capacity: 5, refillPerSecond: 1, now: () => 0 });
  limiter.setOverride('partner', 10, 10);
  assert.deepEqual(limiter.limitsFor('partner'), { capacity: 10, refillPerSecond: 10 });
  assert.deepEqual(limiter.limitsFor('other'), { capacity: 5, refillPerSecond: 1 });
  assert.equal(limiter.tryAcquire('partner').remaining, 9);
  limiter.tryAcquire('k');
  limiter.setOverride('k', 2, 1);
  assert.equal(limiter.tryAcquire('k').remaining, 1);
  limiter.setOverride('k', 50, 1);
  assert.equal(limiter.tryAcquire('k').remaining, 0);
});

test('invalid limits and empty keys fail', () => {
  assert.throws(() => new RateLimiter({ capacity: 0, refillPerSecond: 1 }), RangeError);
  assert.throws(() => new RateLimiter({ capacity: 1, refillPerSecond: 0 }), RangeError);
  const limiter = new RateLimiter({ capacity: 1, refillPerSecond: 1, now: () => 0 });
  assert.throws(() => limiter.setOverride('k', 0, 1), RangeError);
  assert.throws(() => limiter.setOverride('', 1, 1), TypeError);
  assert.throws(() => limiter.tryAcquire(''), TypeError);
});
