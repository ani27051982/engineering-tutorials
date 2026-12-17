// Regression: fixtures/regression/ratelimiter.json
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { ERROR, loadFixture } from '../helpers/fixtures.js';
import { RateLimiter } from '../../microservices/ratelimiter/rate-limiter.js';

for (const c of loadFixture('ratelimiter').cases) {
  test(`rate limiter: ${c.name}`, () => {
    let now = 0;
    const limiter = new RateLimiter({ capacity: c.args.capacity, refillPerSecond: c.args.refill_per_second, now: () => now });
    const actual = c.ops.map(([op, t, ...args]) => {
      now = t;
      try {
        if (op === 'try_acquire') {
          const d = limiter.tryAcquire(args[0]);
          return { allowed: d.allowed, retry_after_ms: d.retryAfterMs, remaining: d.remaining };
        }
        limiter.setOverride(...args);
        return null;
      } catch {
        return ERROR;
      }
    });
    assert.deepEqual(actual, c.expected);
  });
}
