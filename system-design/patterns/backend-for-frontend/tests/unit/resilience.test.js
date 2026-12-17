/**
 * Unit tests for the resilience building blocks, all on a virtual clock.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { VirtualScheduler, mulberry32 } from '../../src/clock.js';
import { Budget, CircuitBreaker, ConcurrencyLimiter, RetryBudget, Singleflight, TtlCache, fullJitter, withDeadline } from '../../src/resilience.js';

describe('withDeadline and Budget', () => {
  it('rejects with a deadline error when the work is slower than the deadline', async () => {
    const t = new VirtualScheduler();
    const slow = t.sleep(500).then(() => 'late');
    const err = await t.settle(() => withDeadline(slow, 100, t, 'catalog.list')).catch((e) => e);
    assert.equal(err.code, 'deadline');
    assert.match(err.message, /catalog.list: deadline of 100 ms exceeded/);
  });

  it('resolves when the work is faster, and fails at once when no time is left', async () => {
    const t = new VirtualScheduler();
    assert.equal(await t.settle(() => withDeadline(t.sleep(50).then(() => 'ok'), 100, t)), 'ok');
    const err = await withDeadline(Promise.resolve(1), 0, t).catch((e) => e);
    assert.equal(err.code, 'deadline');
  });

  it('a budget gives each call the smaller of its own deadline and what is left', async () => {
    const t = new VirtualScheduler();
    const b = new Budget(t, 800);
    assert.equal(b.deadlineFor(150), 150);
    await t.run(700);
    assert.equal(b.remaining(), 100);
    assert.equal(b.deadlineFor(150), 100);
    assert.equal(b.elapsed(), 700);
  });
});

describe('Singleflight', () => {
  it('runs identical concurrent work once and shares the result', async () => {
    const t = new VirtualScheduler();
    const sf = new Singleflight();
    let runs = 0;
    const work = () => {
      runs++;
      return t.sleep(10).then(() => 42);
    };
    const results = await t.settle(() => Promise.all([sf.do('k', work), sf.do('k', work), sf.do('k', work)].map((x) => x.promise)));
    assert.deepEqual(results, [42, 42, 42]);
    assert.equal(runs, 1);
    assert.equal(sf.coalesced, 2);
    assert.equal(sf.has('k'), false, 'forgotten once settled');
  });

  it('forgets a failure so the next caller tries again', async () => {
    const sf = new Singleflight();
    await assert.rejects(sf.do('k', async () => {
      throw new Error('boom');
    }).promise);
    assert.equal(await sf.do('k', async () => 'second').promise, 'second');
  });
});

describe('TtlCache', () => {
  it('expires entries after their TTL and keeps versions', async () => {
    const t = new VirtualScheduler();
    const c = new TtlCache(t);
    c.set('a', { x: 1 }, 1000, 3);
    assert.equal(c.get('a').version, 3);
    await t.run(999);
    assert.ok(c.get('a'));
    await t.run(1000);
    assert.equal(c.get('a'), undefined);
    assert.equal(c.hits, 2);
    assert.equal(c.misses, 1);
  });

  it('evicts the least recently used entry and ignores a zero TTL', () => {
    const t = new VirtualScheduler();
    const c = new TtlCache(t, { maxEntries: 2 });
    c.set('a', 1, 100);
    c.set('b', 2, 100);
    c.get('a');
    c.set('c', 3, 100);
    assert.equal(c.get('b'), undefined);
    assert.ok(c.get('a'));
    c.set('d', 4, 0);
    assert.equal(c.get('d'), undefined);
    assert.equal(c.evictions, 1);
  });
});

describe('ConcurrencyLimiter', () => {
  it('admits up to maxInFlight, queues up to maxQueue, refuses the rest at once', async () => {
    const l = new ConcurrencyLimiter({ maxInFlight: 2, maxQueue: 1 });
    const r1 = await l.acquire();
    await l.acquire();
    const queued = l.acquire();
    const err = await l.acquire().catch((e) => e);
    assert.equal(err.code, 'overloaded');
    assert.equal(l.rejected, 1);
    r1();
    const r3 = await queued; // the released slot is handed to the waiter
    assert.equal(l.inFlight, 2);
    r3();
    r3(); // releasing twice is harmless
    assert.equal(l.inFlight, 1);
  });

  it('a waiter that gives up leaves the queue', async () => {
    const l = new ConcurrencyLimiter({ maxInFlight: 1, maxQueue: 5 });
    const release = await l.acquire();
    const ac = new AbortController();
    const waiting = l.acquire(ac.signal);
    ac.abort();
    assert.equal((await waiting.catch((e) => e)).code, 'deadline');
    assert.equal(l.queue.length, 0);
    release();
    assert.equal(l.inFlight, 0);
  });
});

describe('CircuitBreaker', () => {
  it('opens on a high failure ratio, half-opens after openMs, closes on a good probe', async () => {
    const t = new VirtualScheduler();
    const b = new CircuitBreaker(t, { window: 10, minCalls: 4, failureRatio: 0.5, openMs: 1000 });
    for (const ok of [true, false, false, true]) b.record(ok);
    assert.equal(b.state, 'open');
    assert.equal(b.allow(), false);
    await t.run(1000);
    assert.equal(b.allow(), true);
    assert.equal(b.state, 'half_open');
    assert.equal(b.allow(), false, 'one probe at a time');
    b.record(true);
    assert.equal(b.state, 'closed');
  });

  it('a failed probe opens it again', async () => {
    const t = new VirtualScheduler();
    const b = new CircuitBreaker(t, { minCalls: 2, openMs: 500 });
    b.record(false);
    b.record(false);
    await t.run(500);
    assert.equal(b.allow(), true);
    b.record(false);
    assert.equal(b.state, 'open');
    assert.equal(b.opened, 2);
  });
});

describe('RetryBudget and jitter', () => {
  it('allows retries up to about ratio x first attempts', () => {
    const rb = new RetryBudget({ ratio: 0.1, max: 2 });
    let allowed = 0;
    for (let i = 0; i < 100; i++) {
      rb.deposit();
      if (rb.withdraw()) allowed++;
    }
    assert.ok(allowed <= 12, `allowed ${allowed}`);
    assert.ok(rb.denied > 80);
  });

  it('full jitter stays within [0, min(cap, base * 2^attempt)]', () => {
    const rand = mulberry32(1);
    for (let a = 0; a < 6; a++) {
      for (let i = 0; i < 50; i++) {
        const d = fullJitter(a, rand, { baseMs: 10, capMs: 50 });
        assert.ok(d >= 0 && d <= Math.min(50, 10 * 2 ** a));
      }
    }
  });
});
