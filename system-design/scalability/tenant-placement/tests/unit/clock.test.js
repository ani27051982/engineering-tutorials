/** @author Animesh Kumar Dubey */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { Random, VirtualClock, realTimers } from '../../src/clock.js';

describe('virtual clock', () => {
  it('runs events in the order of time, and of scheduling when the time is the same', () => {
    const clock = new VirtualClock(100);
    const seen = [];
    for (const [ms, name] of [[5, 'c'], [1, 'a'], [5, 'd'], [2, 'b'], [-3, 'now']]) clock.after(ms, () => seen.push(`${name}@${clock.now()}`));
    clock.runSync();
    assert.deepEqual(seen, ['now@100', 'a@101', 'b@102', 'c@105', 'd@105']);
  });

  it('a cancelled event does not run and does not move the time', async () => {
    const clock = new VirtualClock();
    let ran = false;
    clock.after(50, () => (ran = true))();
    await clock.run();
    assert.deepEqual([ran, clock.now()], [false, 0]);
    clock.after(50, () => {})();
    clock.after(10, () => {});
    await clock.settle(() => clock.sleep(20));
    assert.equal(clock.now(), 20);
  });

  it('stops at the given time and goes on from there', async () => {
    const clock = new VirtualClock();
    const seen = [];
    (async () => {
      for (;;) {
        await clock.sleep(10);
        seen.push(clock.now());
      }
    })();
    await clock.run(25);
    assert.deepEqual([seen, clock.now()], [[10, 20], 25]);
    await clock.run(30);
    assert.deepEqual(seen, [10, 20, 30]);
  });

  it('settle returns the value, passes errors on, and notices when nothing will ever happen', async () => {
    const clock = new VirtualClock();
    assert.equal(await clock.settle(async () => 7), 7);
    await assert.rejects(clock.settle(async () => {
      await clock.sleep(5);
      throw new Error('on purpose');
    }), /on purpose/);
    await assert.rejects(clock.settle(() => new Promise(() => {})), /has not finished/);
  });

  it('many events in random order come out sorted', () => {
    const [clock, random] = [new VirtualClock(), new Random(1)];
    const seen = [];
    for (let i = 0; i < 2000; i++) clock.after(random.int(500), () => seen.push(clock.now()));
    clock.runSync(10_000);
    assert.deepEqual(seen, [...seen].sort((a, b) => a - b));
    assert.deepEqual([seen.length, clock.now()], [2000, 10_000]);
  });
});

describe('chance', () => {
  it('is the same for the same seed and has the right means', () => {
    const [a, b] = [new Random(9), new Random(9)];
    assert.deepEqual(Array.from({ length: 5 }, () => a.next()), Array.from({ length: 5 }, () => b.next()));
    const n = 20_000;
    const mean = (f) => Array.from({ length: n }, f).reduce((x, y) => x + y, 0) / n;
    assert.ok(Math.abs(mean(() => a.next()) - 0.5) < 0.01);
    assert.ok(Math.abs(mean(() => a.exponential(3)) - 3) < 0.1);
    assert.ok(Math.abs(mean(() => a.normal())) < 0.03);
    assert.ok(Math.abs(mean(() => (a.chance(0.2) ? 1 : 0)) - 0.2) < 0.02);
    assert.ok(['x', 'y'].includes(a.pick(['x', 'y'])));
  });
});

it('the real clock waits, and a cancelled timer does not fire', async () => {
  let fired = false;
  const cancel = realTimers.after(1, () => (fired = true));
  cancel();
  await realTimers.sleep(20);
  assert.equal(fired, false);
  assert.ok(realTimers.now() > 1.7e12, 'milliseconds since 1970');
});
