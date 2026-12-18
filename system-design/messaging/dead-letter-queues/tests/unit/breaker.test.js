/**
 * The rate monitor (DLQ rate against a learned baseline) and the circuit
 * breaker built on it.
 *
 * Author: Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { Breaker, RateMonitor } from '../../src/breaker.js';
import { SimClock } from '../../src/clock.js';

/** Records `n` outcomes per second for `sec` seconds, `badRatio` of them bad. */
function feed(clock, target, { sec, n = 100, badRatio }) {
  for (let s = 0; s < sec; s++) {
    for (let i = 0; i < n; i++) {
      clock.run(clock.now() + 1000 / n);
      target.record(i < n * badRatio);
    }
  }
}

describe('RateMonitor', () => {
  it('learns the normal DLQ ratio (0.2%) and fires above 10x it, never below the floor', () => {
    const clock = new SimClock();
    const m = new RateMonitor({ clock, floor: 0.01, factor: 10 });
    feed(clock, m, { sec: 120, n: 500, badRatio: 0.002 });
    assert.ok(Math.abs(m.baseline - 0.002) < 0.0005, `baseline ${m.baseline}`);
    assert.ok(Math.abs(m.limit() - 10 * m.baseline) < 1e-12, '10x the baseline, above the 1% floor');
    const quiet = new RateMonitor({ clock, floor: 0.01, factor: 10 });
    assert.equal(quiet.limit(), 0.01, 'with no baseline yet the floor wins');
    assert.equal(m.firing(), false);
    feed(clock, m, { sec: 3, badRatio: 0.4 });
    assert.equal(m.firing(), true);
  });

  it('a storm does not teach it that storms are normal', () => {
    const clock = new SimClock();
    const m = new RateMonitor({ clock, floor: 0.01, factor: 10 });
    feed(clock, m, { sec: 60, n: 500, badRatio: 0.002 });
    const before = m.baseline;
    feed(clock, m, { sec: 60, badRatio: 0.4 });
    assert.ok(Math.abs(m.baseline - before) < 0.0002, 'stormy buckets are not folded into the baseline');
  });

  it('needs enough samples before it may fire', () => {
    const clock = new SimClock();
    const m = new RateMonitor({ clock, minCount: 50, minBad: 10 });
    for (let i = 0; i < 9; i++) m.record(true);
    assert.equal(m.firing(), false, '9 bad of 9 is not a storm yet');
  });
});

describe('Breaker', () => {
  const make = (clock, changes) => new Breaker({
    name: 't', clock, cooldownMs: 10_000, maxCooldownMs: 40_000, probe: 20,
    monitor: new RateMonitor({ clock, minCount: 50, minBad: 20, floor: 0.05, factor: 0 }), onChange: (to) => changes.push(to),
  });

  it('opens on a storm, half-opens after the cooldown, closes when the probe is healthy', () => {
    const clock = new SimClock();
    const changes = [];
    const b = make(clock, changes);
    feed(clock, b, { sec: 2, badRatio: 0.5 });
    assert.equal(b.state, 'open');
    assert.equal(b.allow(), false);
    clock.run(clock.now() + 10_000);
    assert.equal(b.state, 'half_open');
    let let_through = 0;
    while (b.allow()) let_through++;
    assert.equal(let_through, 20, 'only the probe budget gets through');
    for (let i = 0; i < 20; i++) b.record(false);
    assert.equal(b.state, 'closed');
    assert.deepEqual(changes, ['open', 'half_open', 'closed']);
  });

  it('a bad probe opens it again with twice the cooldown', () => {
    const clock = new SimClock();
    const b = make(clock, []);
    feed(clock, b, { sec: 2, badRatio: 0.5 });
    clock.run(clock.now() + 10_000);
    for (let i = 0; i < 20; i++) b.record(i % 2 === 0);
    assert.equal(b.state, 'open');
    const reopened = clock.now();
    clock.run(reopened + 19_999);
    assert.equal(b.state, 'open');
    clock.run(reopened + 20_000);
    assert.equal(b.state, 'half_open');
    assert.equal(b.stats.opened, 2);
  });
});
