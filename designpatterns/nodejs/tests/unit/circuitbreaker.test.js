// Unit tests: microservices/circuitbreaker
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { CircuitBreaker, CircuitOpenError, CircuitState } from '../../microservices/circuitbreaker/circuit-breaker.js';

function fakeClock() {
  let t = 0;
  return { now: () => t, set: (v) => (t = v) };
}
const ok = () => 'ok';
const fail = () => {
  throw new Error('down');
};

test('opens after the threshold of consecutive failures', async () => {
  const clock = fakeClock();
  const cb = new CircuitBreaker({ failureThreshold: 2, resetTimeoutMs: 100, now: clock.now });
  await assert.rejects(cb.call(fail), /down/);
  assert.equal(cb.state, CircuitState.CLOSED);
  await assert.rejects(cb.call(fail), /down/);
  assert.equal(cb.state, CircuitState.OPEN);
});

test('open circuit rejects without calling the operation', async () => {
  const clock = fakeClock();
  const cb = new CircuitBreaker({ failureThreshold: 1, resetTimeoutMs: 100, now: clock.now });
  await assert.rejects(cb.call(fail));
  let called = false;
  clock.set(40);
  const err = await cb.call(() => (called = true)).catch((e) => e);
  assert.ok(err instanceof CircuitOpenError);
  assert.equal(err.statusCode, 503);
  assert.equal(err.retryAfterMs, 60);
  assert.equal(called, false);
});

test('success resets the failure count', async () => {
  const cb = new CircuitBreaker({ failureThreshold: 2, resetTimeoutMs: 100, now: () => 0 });
  await assert.rejects(cb.call(fail));
  assert.equal(await cb.call(ok), 'ok');
  assert.equal(cb.failureCount, 0);
  await assert.rejects(cb.call(fail));
  assert.equal(cb.state, CircuitState.CLOSED);
});

test('half-open trial success closes, failure reopens', async () => {
  const clock = fakeClock();
  const cb = new CircuitBreaker({ failureThreshold: 1, resetTimeoutMs: 100, now: clock.now });
  await assert.rejects(cb.call(fail));
  clock.set(100);
  await assert.rejects(cb.call(fail), /down/);
  assert.equal(cb.state, CircuitState.OPEN);
  clock.set(150);
  await assert.rejects(cb.call(ok), CircuitOpenError, 'new timeout counts from the trial failure');
  clock.set(200);
  assert.equal(await cb.call(ok), 'ok');
  assert.equal(cb.state, CircuitState.CLOSED);
});

test('async operations are supported', async () => {
  const cb = new CircuitBreaker({ failureThreshold: 1, resetTimeoutMs: 10 });
  assert.equal(await cb.call(async () => 42), 42);
});

test('invalid options are rejected', () => {
  assert.throws(() => new CircuitBreaker({ failureThreshold: 0, resetTimeoutMs: 1 }), RangeError);
  assert.throws(() => new CircuitBreaker({ failureThreshold: 1, resetTimeoutMs: -1 }), RangeError);
});
