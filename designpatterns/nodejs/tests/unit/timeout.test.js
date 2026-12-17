// Unit tests: microservices/timeout
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import {
  CallTimeoutError,
  Deadline,
  DeadlineExceededError,
  ManualClock,
  SimulatedDownstream,
  TimeLimiter,
} from '../../microservices/timeout/timeout.js';

test('a fast answer is returned', async () => {
  const clock = new ManualClock();
  assert.equal(await new TimeLimiter(clock.now).call(100, new SimulatedDownstream(clock, 40, 'price').call), 'price');
  assert.equal(clock.now(), 40);
});

test('a slow call gives up at the timeout', async () => {
  const clock = new ManualClock();
  const err = await new TimeLimiter(clock.now).call(100, new SimulatedDownstream(clock, 250, 'late').call).catch((e) => e);
  assert.ok(err instanceof CallTimeoutError);
  assert.equal(err.statusCode, 504);
  assert.equal(clock.now(), 100);
});

test('finishing exactly at the timeout is in time', async () => {
  const clock = new ManualClock();
  assert.equal(await new TimeLimiter(clock.now).call(100, new SimulatedDownstream(clock, 100, 'ok').call), 'ok');
});

test('a downstream that ignores its timeout still times out', async () => {
  const clock = new ManualClock();
  const ignores = async () => {
    clock.advance(500);
    return 'too late';
  };
  await assert.rejects(new TimeLimiter(clock.now).call(100, ignores), CallTimeoutError);
});

test('the deadline passes down the remaining budget', async () => {
  const clock = new ManualClock();
  const deadline = new Deadline(clock.now, 1000);
  const given = [];
  const recording = (t) => {
    given.push(t);
    clock.advance(300);
    return t;
  };
  await deadline.call(recording);
  await deadline.call(recording, 500);
  await deadline.call(recording, 10_000);
  assert.deepEqual(given, [1000, 500, 400]);
  assert.equal(deadline.remainingMs(), 100);
});

test('a spent deadline stops without calling', async () => {
  const clock = new ManualClock();
  const deadline = new Deadline(clock.now, 100);
  const slow = new SimulatedDownstream(clock, 500, 'x');
  await assert.rejects(deadline.call(slow.call), CallTimeoutError);
  assert.equal(deadline.isExpired(), true);
  await assert.rejects(deadline.call(slow.call), DeadlineExceededError);
  assert.equal(slow.calls, 1);
  clock.advance(50);
  assert.equal(deadline.remainingMs(), 0);
});

test('invalid arguments fail', async () => {
  const clock = new ManualClock();
  assert.throws(() => new Deadline(clock.now, -1), RangeError);
  await assert.rejects(new TimeLimiter(clock.now).call(0, () => 1), RangeError);
  await assert.rejects(new Deadline(clock.now, 100).call(() => 1, 0), RangeError);
  assert.throws(() => new SimulatedDownstream(clock, -5, 'x'), RangeError);
});
