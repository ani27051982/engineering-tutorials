// Regression: named tests for the resilience lessons (bulkhead, ratelimiter,
// timeout, fallback, healthcheck). Each test name says which bug it guards against.
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { Admission, Bulkhead, BulkheadFullError } from '../../microservices/bulkhead/bulkhead.js';
import { MAX_LIMIT, RateLimiter } from '../../microservices/ratelimiter/rate-limiter.js';
import { RetryPolicy } from '../../microservices/retry/retry.js';
import {
  CallTimeoutError,
  Deadline,
  DeadlineExceededError,
  ManualClock,
  SimulatedDownstream,
} from '../../microservices/timeout/timeout.js';
import { FallbackChain, FallbackSource } from '../../microservices/fallback/fallback.js';
import { HealthChecker, down, up } from '../../microservices/healthcheck/health-check.js';

test('bug: bulkhead release gave the slot to the newest queued call instead of the oldest', () => {
  const b = new Bulkhead('payments', 1, 3);
  ['first', 'second', 'third'].forEach((id) => b.acquire(id));
  assert.equal(b.release('first'), 'second');
  assert.equal(b.release('second'), 'third');
});

test('bug: bulkhead execute leaked its slot when the call failed', async () => {
  const b = new Bulkhead('payments', 1, 0);
  for (let i = 0; i < 3; i += 1) {
    await assert.rejects(b.execute(async () => { throw new Error('payments down'); }));
  }
  assert.equal(await b.execute(() => 'still usable'), 'still usable');
});

test('bug: bulkhead execute overtook calls waiting in the queue', async () => {
  const b = new Bulkhead('payments', 1, 1);
  b.acquire('slow');
  assert.equal(b.acquire('waiting'), Admission.QUEUED);
  await assert.rejects(b.execute(() => 'jump the queue'), BulkheadFullError);
  assert.equal(b.release('slow'), 'waiting');
});

test('bug: rate limiter lost the fractional refill between requests', () => {
  let now = 0;
  const limiter = new RateLimiter({ capacity: 1, refillPerSecond: 1, now: () => now });
  limiter.tryAcquire('k');
  now = 600;
  assert.equal(limiter.tryAcquire('k').allowed, false);
  now = 1000;
  assert.equal(limiter.tryAcquire('k').allowed, true);
});

test('bug: rate limiter retryAfterMs rounded down, so the client came back too early', () => {
  let now = 0;
  const limiter = new RateLimiter({ capacity: 1, refillPerSecond: 3, now: () => now });
  limiter.tryAcquire('k');
  now += limiter.tryAcquire('k').retryAfterMs;
  assert.equal(limiter.tryAcquire('k').allowed, true);
});

test('bug: rate limiter drained or double-refilled when the clock went backwards', () => {
  let now = 10_000;
  const limiter = new RateLimiter({ capacity: 2, refillPerSecond: 1, now: () => now });
  limiter.tryAcquire('k');
  limiter.tryAcquire('k');
  now = 5_000;
  assert.equal(limiter.tryAcquire('k').retryAfterMs, 1000);
  now = 10_500;
  assert.equal(limiter.tryAcquire('k').allowed, false);
});

test('bug: deadline gave every call the full budget instead of the remaining budget', async () => {
  const clock = new ManualClock();
  const deadline = new Deadline(clock.now, 1000);
  await deadline.call(new SimulatedDownstream(clock, 700, 'a').call);
  await assert.rejects(deadline.call(new SimulatedDownstream(clock, 700, 'b').call), CallTimeoutError);
  assert.equal(clock.now(), 1000);
  await assert.rejects(deadline.call(new SimulatedDownstream(clock, 1, 'c').call), DeadlineExceededError);
});

test('bug: fallback cached the default value and hid real data afterwards', async () => {
  let healthy = false;
  const chain = new FallbackChain((user) => {
    if (!healthy) throw new Error('down');
    return `recs-${user}`;
  }, () => 'bestsellers');
  assert.equal((await chain.get('u1')).source, FallbackSource.DEFAULT);
  healthy = true;
  await chain.get('u1');
  healthy = false;
  assert.equal((await chain.get('u1')).source, FallbackSource.CACHE);
});

test('bug: liveness depended on the database, so a DB outage restarted every pod', async () => {
  const health = new HealthChecker({ now: () => 0, ttlMs: 0 });
  health.register('database', true, () => down('connection refused'));
  assert.equal((await health.readiness()).httpStatus, 503);
  assert.equal((await health.liveness()).httpStatus, 200);
});

test('bug: health cache served a stale result one tick past the ttl (<= instead of <)', async () => {
  let now = 0;
  const answers = [up(), down('x')];
  const health = new HealthChecker({ now: () => now, ttlMs: 100 });
  health.register('database', true, () => answers.shift());
  await health.readiness();
  now = 100;
  assert.equal((await health.readiness()).status, 'DOWN');
});

test('bug: retry without a base delay waited NaN ms once multiplier ** i reached Infinity', () => {
  const policy = new RetryPolicy({ maxAttempts: 2000, baseDelayMs: 0, multiplier: 2, maxDelayMs: 1000 });
  assert.equal(policy.delayFor(1999), 0);
});

test('bug: a limit above 2^53 milli-tokens was accepted and then counted inexactly', () => {
  assert.throws(() => new RateLimiter({ capacity: Number.MAX_SAFE_INTEGER, refillPerSecond: 1 }), RangeError);
  const limiter = new RateLimiter({ capacity: 1, refillPerSecond: 1, now: () => 0 });
  assert.throws(() => limiter.setOverride('k', 1, MAX_LIMIT + 1), RangeError);
  limiter.setOverride('k', MAX_LIMIT, MAX_LIMIT);
  assert.equal(limiter.tryAcquire('k').remaining, MAX_LIMIT - 1);
});
