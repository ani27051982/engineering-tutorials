/**
 * Asynchronous invocation: retries, throttle backoff, maximum event age,
 * the dead-letter queue.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { AsyncInvoker, backoffMs } from '../../src/async.js';
import { mulberry32 } from '../../src/clock.js';
import { fixedFn, simPlatform } from '../helpers.js';

const failing = (name) => fixedFn(name, { handler: () => {
  throw Object.assign(new Error('upstream 503'), { name: 'UpstreamError' });
} });

describe('async invocation', () => {
  it('retries a failing event twice, 1 then 2 minutes later, then dead-letters it with the reason', () => {
    const w = simPlatform();
    w.platform.register(failing('f'));
    const runs = [];
    const inv = new AsyncInvoker({ platform: w.platform, clock: w.clock });
    w.platform.onReport = (r) => runs.push({ arrived: r.at - r.latencyMs, ended: r.at, attempt: r.attempt });
    inv.invoke('f', { n: 1 });
    w.run(600_000);
    assert.deepEqual(runs.map((r) => r.attempt), [1, 2, 3]);
    assert.ok(Math.abs(runs[1].arrived - runs[0].ended - 60_000) < 0.01, 'retry 1 one minute after attempt 1 failed');
    assert.ok(Math.abs(runs[2].arrived - runs[1].ended - 120_000) < 0.01, 'retry 2 two minutes after attempt 2 failed');
    assert.equal(inv.dlq.size, 1);
    const [d] = inv.dlq.items;
    assert.equal(d.reason, 'RetriesExhausted');
    assert.equal(d.attempts, 3);
    assert.equal(d.lastError, 'upstream 503');
    assert.equal(inv.depth, 0);
  });

  it('does not count throttles as attempts: a throttled event waits and runs later', () => {
    const w = simPlatform({ accountLimit: 2, minUnreserved: 1 });
    w.platform.register(fixedFn('f', { ioMs: 2000 }));
    const inv = new AsyncInvoker({ platform: w.platform, clock: w.clock, rand: mulberry32(1) });
    for (let i = 0; i < 10; i++) inv.invoke('f', { i });
    w.run(600_000);
    assert.equal(inv.stats.succeeded, 10);
    assert.ok(inv.stats.throttleRetries > 0);
    assert.deepEqual(inv.stats.attemptsHistogram, { 1: 10 });
    assert.equal(inv.dlq.size, 0);
  });

  it('dead-letters an event that gets older than the maximum event age', () => {
    const w = simPlatform();
    w.platform.register(fixedFn('f', { def: { reserved: 0 } }));
    const inv = new AsyncInvoker({ platform: w.platform, clock: w.clock, maxEventAgeMs: 60_000 });
    inv.invoke('f', {});
    w.run(600_000);
    assert.deepEqual(inv.dlq.byReason, { MaxEventAgeExceeded: 1 });
    assert.ok(inv.dlq.items[0].ageMs <= 60_000);
  });

  it('carries events through a short outage with the retries', () => {
    const w = simPlatform();
    w.platform.register(fixedFn('f', { handler: (_e, ctx) => {
      if (ctx.now() < 30_000) throw new Error('down');
    } }));
    const inv = new AsyncInvoker({ platform: w.platform, clock: w.clock });
    for (let i = 0; i < 5; i++) inv.invoke('f', { i });
    w.run(600_000);
    assert.equal(inv.stats.succeeded, 5);
    assert.deepEqual(inv.stats.attemptsHistogram, { 2: 5 });
  });

  it('refuses an unknown function at once', () => {
    const w = simPlatform();
    const inv = new AsyncInvoker({ platform: w.platform, clock: w.clock });
    assert.throws(() => inv.invoke('nope', {}), /no such function/);
  });

  it('backs off with equal jitter, capped', () => {
    const rand = mulberry32(3);
    for (let n = 1; n <= 20; n++) {
      const ms = backoffMs(n, { baseMs: 1000, capMs: 300_000 }, rand);
      const top = Math.min(300_000, 1000 * 2 ** (n - 1));
      assert.ok(ms >= top / 2 && ms <= top, `attempt ${n}: ${ms}`);
    }
  });
});
