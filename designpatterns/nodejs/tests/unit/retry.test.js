// Unit tests: microservices/retry
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { RetryPolicy, retry, RetryExhaustedError, realSleep } from '../../microservices/retry/retry.js';

function recorder() {
  const delays = [];
  return { delays, sleep: async (ms) => void delays.push(ms) };
}
const base = { maxAttempts: 4, baseDelayMs: 100, multiplier: 2, maxDelayMs: 300 };

test('delayFor grows exponentially and is capped', () => {
  const policy = new RetryPolicy(base);
  assert.deepEqual([0, 1, 2, 3].map((i) => policy.delayFor(i)), [100, 200, 300, 300]);
});

test('returns the first successful result and passes the attempt number', async () => {
  const r = recorder();
  const seen = [];
  const value = await retry(
    (attempt) => {
      seen.push(attempt);
      if (attempt < 3) throw new Error('flaky');
      return 'done';
    },
    { ...base, sleep: r.sleep },
  );
  assert.equal(value, 'done');
  assert.deepEqual(seen, [1, 2, 3]);
  assert.deepEqual(r.delays, [100, 200]);
});

test('gives up with RetryExhaustedError carrying the last error', async () => {
  const r = recorder();
  let n = 0;
  const err = await retry(() => {
    n += 1;
    throw new Error(`fail ${n}`);
  }, { ...base, sleep: r.sleep }).catch((e) => e);
  assert.ok(err instanceof RetryExhaustedError);
  assert.equal(err.attempts, 4);
  assert.equal(err.cause.message, 'fail 4');
  assert.deepEqual(r.delays, [100, 200, 300]);
});

test('shouldRetry=false fails fast', async () => {
  const r = recorder();
  const err = await retry(() => {
    throw new Error('400');
  }, { ...base, sleep: r.sleep, shouldRetry: () => false }).catch((e) => e);
  assert.equal(err.attempts, 1);
  assert.deepEqual(r.delays, []);
});

test('jitter hook adjusts each delay', async () => {
  const r = recorder();
  await retry(() => {
    throw new Error('x');
  }, { ...base, maxAttempts: 3, sleep: r.sleep, jitter: (d, i) => d + i }).catch(() => {});
  assert.deepEqual(r.delays, [100, 201]);
});

test('invalid configuration is rejected', () => {
  assert.throws(() => new RetryPolicy({ ...base, maxAttempts: 0 }), RangeError);
  assert.throws(() => new RetryPolicy({ ...base, multiplier: 0.5 }), RangeError);
  assert.throws(() => new RetryPolicy({ ...base, baseDelayMs: -1 }), RangeError);
});

test('realSleep resolves after a timer', async () => {
  await realSleep(1);
});
