/**
 * Unit tests: atomic quota reservations (src/quota.js) and long-poll
 * notifications with coalescing and jitter (src/notify.js), both on a
 * manual clock with fake timers.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { ManualClock } from '../../src/clock.js';
import { Notifier } from '../../src/notify.js';
import { QuotaService } from '../../src/quota.js';

describe('QuotaService', () => {
  it('reserve checks and holds in one step: the second of two concurrent uploads gets 507', () => {
    const q = new QuotaService({ defaultLimit: 100 });
    q.reserve('ana', 60, 'up1');
    assert.throws(() => q.reserve('ana', 60, 'up2'), { status: 507 });
    assert.deepEqual(q.get('ana'), { limit: 100, used: 0, reserved: 60, free: 40 });
    assert.equal(q.rejections, 1);
  });

  it('the naive check lets both through: together they overshoot (the anomaly)', () => {
    const q = new QuotaService({ defaultLimit: 100 });
    assert.equal(q.naiveCheck('ana', 60) && q.naiveCheck('ana', 60), true);
    q.adjust('ana', 60);
    q.adjust('ana', 60);
    assert.ok(q.get('ana').used > q.get('ana').limit);
  });

  it('commit and release are idempotent, and a closed id cannot reserve again', () => {
    const q = new QuotaService({ defaultLimit: 100 });
    q.reserve('ana', 30, 'up1');
    q.commit('up1');
    q.commit('up1');
    q.release('up1');
    q.reserve('ana', 30, 'up1');
    assert.deepEqual(q.get('ana'), { limit: 100, used: 30, reserved: 0, free: 70 });
    q.reserve('ana', 20, 'up2');
    q.release('up2');
    q.release('up2');
    assert.equal(q.get('ana').reserved, 0);
  });

  it('a repeated reserve with the same id is not charged twice', () => {
    const q = new QuotaService({ defaultLimit: 100 });
    q.reserve('ana', 50, 'up1');
    q.reserve('ana', 50, 'up1');
    assert.equal(q.get('ana').reserved, 50);
  });
});

/** Fake timers on a manual clock; run(t) fires everything due by t. */
function fakeTimers(clock) {
  const pending = [];
  return {
    pending,
    setTimeout: (fn, ms) => {
      const e = { at: clock.now() + ms, fn, live: true };
      pending.push(e);
      return e;
    },
    clearTimeout: (e) => {
      if (e) e.live = false;
    },
    run(t) {
      for (;;) {
        const due = pending.filter((e) => e.live && e.at <= t).sort((a, b) => a.at - b.at)[0];
        if (!due) break;
        due.live = false;
        clock.set(due.at);
        due.fn();
      }
      clock.set(t);
    },
  };
}

describe('Notifier', () => {
  const setup = (options = {}) => {
    const clock = new ManualClock(0);
    const timers = fakeTimers(clock);
    const heads = new Map();
    const n = new Notifier({ head: (ns) => heads.get(ns) ?? 0, clock, timers, ...options });
    const bump = (ns) => {
      heads.set(ns, (heads.get(ns) ?? 0) + 1);
      n.publish(ns, heads.get(ns));
    };
    return { n, clock, timers, heads, bump };
  };

  it('wakes a waiting device as soon as one of its namespaces moves', () => {
    const { n, bump } = setup();
    const got = [];
    n.subscribe({ cursors: new Map([['a', 0], ['b', 0]]), timeoutMs: 60_000, onChange: (r) => got.push(r) });
    assert.equal(n.waiting(), 1);
    bump('b');
    assert.deepEqual(got, [{ changed: ['b'], timedOut: false }]);
    assert.equal(n.waiting(), 0);
  });

  it('answers at once when the cursor is already behind', () => {
    const { n, heads } = setup();
    heads.set('a', 3);
    const got = [];
    n.subscribe({ cursors: new Map([['a', 1]]), timeoutMs: 60_000, onChange: (r) => got.push(r) });
    assert.deepEqual(got, [{ changed: ['a'], timedOut: false }]);
  });

  it('times out with no change', () => {
    const { n, timers } = setup();
    const got = [];
    n.subscribe({ cursors: new Map([['a', 0]]), timeoutMs: 30_000, onChange: (r) => got.push(r) });
    timers.run(29_999);
    assert.equal(got.length, 0);
    timers.run(30_000);
    assert.deepEqual(got, [{ changed: [], timedOut: true }]);
    assert.equal(n.timeouts, 1);
  });

  it('coalescing: a device signalled recently waits out coalesceMs, so a burst becomes one pull', () => {
    const { n, timers, bump, heads } = setup({ coalesceMs: 1000, jitter: 0 });
    let cursor = 0;
    const pulls = [];
    const listen = () => n.subscribe({ cursors: new Map([['a', cursor]]), timeoutMs: 60_000, device: 'd1', onChange: (r) => {
      if (r.changed.length) {
        pulls.push(heads.get('a'));
        cursor = heads.get('a');
      }
      listen();
    } });
    listen();
    bump('a'); // first signal is immediate
    for (let t = 100; t <= 900; t += 100) {
      timers.run(t);
      bump('a');
    }
    timers.run(5000);
    assert.deepEqual(pulls, [1, 10]);
    assert.ok(n.coalesced >= 1);
  });

  it('jitter spreads delayed signals over [due, due + jitter * coalesceMs)', () => {
    const fireTimes = [];
    for (const r of [0, 0.5, 0.99]) {
      const { n, timers, bump, clock } = setup({ coalesceMs: 1000, jitter: 0.5, rand: () => r });
      n.subscribe({ cursors: new Map([['a', 0]]), timeoutMs: 60_000, device: 'd', onChange: () => {} });
      bump('a');
      n.subscribe({ cursors: new Map([['a', 1]]), timeoutMs: 60_000, device: 'd', onChange: () => fireTimes.push(clock.now()) });
      bump('a');
      timers.run(10_000);
    }
    assert.deepEqual(fireTimes, [1000, 1250, 1495]);
  });

  it('forgets a device once its waiting time is over, so made-up device names do not pile up', () => {
    const { n, heads, clock } = setup({ coalesceMs: 1000, jitter: 0 });
    heads.set('a', 1);
    const signal = (device) => n.subscribe({ cursors: new Map([['a', 0]]), timeoutMs: 60_000, device, onChange: () => {} });
    for (let i = 0; i < 100; i++) signal(`d${i}`);
    assert.equal(n.remembered(), 100);
    clock.advance(1000);
    signal('late');
    assert.equal(n.remembered(), 1);
    const plain = setup();
    plain.heads.set('a', 1);
    plain.n.subscribe({ cursors: new Map([['a', 0]]), timeoutMs: 60_000, device: 'd', onChange: () => {} });
    assert.equal(plain.n.remembered(), 0, 'nothing to remember while grouping is off');
  });

  it('cancel drops a subscription without calling it', () => {
    const { n, bump } = setup();
    let called = false;
    const w = n.subscribe({ cursors: new Map([['a', 0]]), timeoutMs: 60_000, onChange: () => { called = true; } });
    n.cancel(w);
    bump('a');
    assert.equal(called, false);
    assert.equal(n.waiting(), 0);
  });

  it('wait() resolves on abort (the HTTP client went away)', async () => {
    const { n } = setup();
    const ac = new AbortController();
    const p = n.wait(new Map([['a', 0]]), 60_000, 'd', ac.signal);
    ac.abort();
    assert.deepEqual(await p, { changed: [], timedOut: true });
    assert.equal(n.waiting(), 0);
  });
});
