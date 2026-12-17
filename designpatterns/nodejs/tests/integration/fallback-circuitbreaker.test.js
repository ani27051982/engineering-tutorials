// Integration: fallback chain over the existing retry and circuit breaker
// lessons, plus a health check. While the engine is down the breaker opens;
// the fallback serves each user's last good list (or the default) without
// touching the engine, and readiness reports the open breaker as DEGRADED.
// After the reset timeout one successful trial closes the breaker again.
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { CircuitBreaker, CircuitOpenError, CircuitState } from '../../microservices/circuitbreaker/circuit-breaker.js';
import { RetryPolicy } from '../../microservices/retry/retry.js';
import { FallbackChain, FallbackSource } from '../../microservices/fallback/fallback.js';
import { HealthChecker, down, up } from '../../microservices/healthcheck/health-check.js';

test('an open breaker is served by the fallback and reported as DEGRADED', async () => {
  let now = 0;
  const slept = [];
  const engine = { healthy: true, calls: 0 };
  const recommend = (user) => {
    engine.calls += 1;
    if (!engine.healthy) throw new Error('engine unavailable');
    return `recs-${user}-${engine.calls}`;
  };
  const breaker = new CircuitBreaker({ failureThreshold: 2, resetTimeoutMs: 1000, now: () => now });
  // Retry real engine failures only: an open circuit is not worth retrying.
  const retry = new RetryPolicy({
    maxAttempts: 2, baseDelayMs: 10, multiplier: 2, maxDelayMs: 10,
    sleep: (ms) => void slept.push(ms),
    shouldRetry: (err) => !(err instanceof CircuitOpenError),
  });
  const chain = new FallbackChain((user) => retry.execute(() => breaker.call(() => recommend(user))), () => 'bestsellers');
  const health = new HealthChecker({ now: () => now, ttlMs: 0 });
  health.register('recommendations-breaker', false, () => (breaker.state === CircuitState.OPEN ? down('circuit open') : up()));

  const first = await chain.get('u1');
  assert.equal(first.source, FallbackSource.PRIMARY);

  engine.healthy = false;
  assert.equal((await chain.get('u1')).value, first.value);
  assert.equal(breaker.state, CircuitState.OPEN);
  assert.equal((await health.readiness()).status, 'DEGRADED');

  const callsWhenOpen = engine.calls;
  assert.equal((await chain.get('u1')).source, FallbackSource.CACHE);
  assert.equal((await chain.get('u2')).source, FallbackSource.DEFAULT);
  assert.equal(engine.calls, callsWhenOpen);
  await assert.rejects(breaker.call(() => recommend('probe')), CircuitOpenError);

  engine.healthy = true;
  now += 1000;
  const fresh = await chain.get('u1');
  assert.equal(fresh.source, FallbackSource.PRIMARY);
  assert.notEqual(fresh.value, first.value);
  assert.equal((await health.readiness()).status, 'UP');
  assert.deepEqual(slept, [10]);
});
