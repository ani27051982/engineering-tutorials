/**
 * Unit tests for snowflake.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { ManualClock } from '../../src/clock.js';
import { ClockMovedBackwardsError, DEFAULT_EPOCH_MS, MAX_SEQUENCE, SnowflakeGenerator, decompose } from '../../src/snowflake.js';

const T = DEFAULT_EPOCH_MS + 1_000_000;

describe('SnowflakeGenerator', () => {
  it('packs timestamp, worker id and sequence', () => {
    const gen = new SnowflakeGenerator({ workerId: 7, clock: new ManualClock(T) });
    const id = gen.next();
    assert.equal(id, (1_000_000n << 22n) | (7n << 12n));
    assert.deepEqual(decompose(id), { timestampMs: T, workerId: 7, sequence: 0 });
  });

  it('increments the sequence within one millisecond and resets it on the next', () => {
    const clock = new ManualClock(T);
    const gen = new SnowflakeGenerator({ workerId: 1, clock });
    assert.equal(decompose(gen.next()).sequence, 0);
    assert.equal(decompose(gen.next()).sequence, 1);
    clock.advance(1);
    assert.equal(decompose(gen.next()).sequence, 0);
  });

  it('produces strictly increasing unique IDs', () => {
    const clock = new ManualClock(T);
    const gen = new SnowflakeGenerator({ workerId: 3, clock });
    let last = -1n;
    for (let i = 0; i < 10_000; i++) {
      if (i % 1000 === 999) clock.advance(1);
      const id = gen.next();
      assert.ok(id > last);
      last = id;
    }
  });

  it('waits for the next millisecond when the sequence overflows', () => {
    // A clock that reports T for the first 4,096 + 3 reads, then T + 1.
    let reads = 0;
    const clock = { now: () => (reads++ < MAX_SEQUENCE + 4 ? T : T + 1) };
    const gen = new SnowflakeGenerator({ workerId: 0, clock, maxSpins: 10 });
    for (let i = 0; i <= MAX_SEQUENCE; i++) gen.next();
    const overflow = decompose(gen.next());
    assert.deepEqual(overflow, { timestampMs: T + 1, workerId: 0, sequence: 0 });
  });

  it('fails loudly if the clock never advances after an overflow', () => {
    const gen = new SnowflakeGenerator({ workerId: 0, clock: new ManualClock(T), maxSpins: 5 });
    for (let i = 0; i <= MAX_SEQUENCE; i++) gen.next();
    assert.throws(() => gen.next(), /did not advance/);
  });

  it('refuses to run when the clock moves backwards', () => {
    const clock = new ManualClock(T);
    const gen = new SnowflakeGenerator({ workerId: 0, clock });
    gen.next();
    clock.advance(-5);
    assert.throws(() => gen.next(), ClockMovedBackwardsError);
  });

  it('validates the worker id and the epoch', () => {
    assert.throws(() => new SnowflakeGenerator({ workerId: 1024 }), RangeError);
    assert.throws(() => new SnowflakeGenerator({ workerId: -1 }), RangeError);
    const early = new SnowflakeGenerator({ workerId: 0, clock: new ManualClock(DEFAULT_EPOCH_MS - 1) });
    assert.throws(() => early.next(), /before the generator epoch/);
  });

  it('gives different workers different IDs at the same instant', () => {
    const clock = new ManualClock(T);
    const a = new SnowflakeGenerator({ workerId: 1, clock }).next();
    const b = new SnowflakeGenerator({ workerId: 2, clock }).next();
    assert.notEqual(a, b);
  });
});
