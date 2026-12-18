/**
 * The platform: cold and warm starts, scale to zero, concurrency limits,
 * reserved and provisioned concurrency, timeouts, memory, billing.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { ConfigError, cpuFactor, FULL_VCPU_MB, OUTCOME } from '../../src/platform.js';
import { fixedFn, simPlatform } from '../helpers.js';

describe('cold and warm starts', () => {
  it('measures the init phase and the handler phase separately', () => {
    const w = simPlatform();
    w.platform.register(fixedFn('f', { initMs: 200, cpuMs: 10, ioMs: 40 }));
    w.invoke('f');
    w.run();
    const [r] = w.reports;
    assert.equal(r.coldStart, true);
    assert.equal(r.initMs, 200);
    assert.equal(r.durationMs, 50);
    assert.equal(r.latencyMs, 250);
    assert.equal(r.billedMs, 50);
    assert.equal(r.initBilledMs, 200);
  });

  it('reuses an idle instance: the second call is warm and skips init', () => {
    const w = simPlatform();
    w.platform.register(fixedFn('f'));
    w.invoke('f', {}, {}, 0);
    w.invoke('f', {}, {}, 1000);
    w.run();
    assert.deepEqual(w.reports.map((r) => r.coldStart), [true, false]);
    assert.equal(w.reports[1].instanceId, w.reports[0].instanceId);
    assert.equal(w.reports[1].latencyMs, 50);
  });

  it('starts one instance per concurrent request (no instance runs two at once)', () => {
    const w = simPlatform();
    w.platform.register(fixedFn('f'));
    for (let i = 0; i < 5; i++) w.invoke('f');
    w.run();
    assert.equal(new Set(w.reports.map((r) => r.instanceId)).size, 5);
    assert.equal(w.platform.stats('f').peakConcurrency, 5);
  });

  it('keeps module state on a warm instance (connections, caches) and loses it on a new one', () => {
    const w = simPlatform();
    w.platform.register(fixedFn('f', { handler: (_e, ctx) => (ctx.instance.calls = (ctx.instance.calls ?? 0) + 1) }));
    w.invoke('f', {}, {}, 0);
    w.invoke('f', {}, {}, 1000);
    w.invoke('f', {}, {}, 2000);
    w.run();
    assert.deepEqual(w.reports.map((r) => r.value), [1, 2, 3]);
  });

  it('scales to zero after the idle timeout; the next call is cold again', () => {
    const w = simPlatform();
    w.platform.register(fixedFn('f', { def: { idleTimeoutMs: 60_000 } }));
    w.invoke('f', {}, {}, 0);
    w.invoke('f', {}, {}, 59_000);
    w.invoke('f', {}, {}, 59_000 + 60_100);
    w.run(200_000);
    assert.deepEqual(w.reports.map((r) => r.coldStart), [true, false, true]);
    assert.equal(w.platform.stats('f').destroyed.idle, 2);
    assert.equal(w.platform.fn('f').instances.size, 0);
  });

  it('gives more CPU to more memory, up to one full vCPU for a single thread', () => {
    assert.equal(cpuFactor(FULL_VCPU_MB), 1);
    assert.ok(Math.abs(cpuFactor(FULL_VCPU_MB / 2) - 2) < 1e-9);
    assert.equal(cpuFactor(3008), 1);
  });
});

describe('concurrency limits and throttling', () => {
  it('throttles past the account limit with reason account, synchronously', () => {
    const w = simPlatform({ accountLimit: 10, minUnreserved: 2 });
    w.platform.register(fixedFn('f'));
    for (let i = 0; i < 15; i++) w.invoke('f');
    assert.equal(w.reports.length, 5, 'throttles answer at once');
    assert.ok(w.reports.every((r) => r.outcome === OUTCOME.THROTTLED && r.throttleReason === 'account'));
    w.run();
    assert.equal(w.reports.filter((r) => r.outcome === 'ok').length, 10);
  });

  it('reserved concurrency is a cap for its function', () => {
    const w = simPlatform({ accountLimit: 100, minUnreserved: 10 });
    w.platform.register(fixedFn('f', { def: { reserved: 3 } }));
    for (let i = 0; i < 5; i++) w.invoke('f');
    w.run();
    assert.equal(w.platform.stats('f').throttles.function, 2);
    assert.equal(w.platform.stats('f').ok, 3);
  });

  it('reserved concurrency is also a guarantee: other functions cannot take it', () => {
    const w = simPlatform({ accountLimit: 20, minUnreserved: 5 });
    w.platform.register(fixedFn('api', { def: { reserved: 5 } }));
    w.platform.register(fixedFn('batch', { ioMs: 5000, def: { timeoutMs: 10_000 } }));
    for (let i = 0; i < 30; i++) w.invoke('batch');
    for (let i = 0; i < 5; i++) w.invoke('api', {}, {}, 100);
    w.run();
    assert.equal(w.platform.stats('batch').ok, 15, 'the batch job gets the 15 unreserved units');
    assert.equal(w.platform.stats('api').ok, 5, 'the API still gets its 5');
  });

  it('refuses a reservation that leaves less than the unreserved minimum, and provisioned above reserved', () => {
    const w = simPlatform({ accountLimit: 100, minUnreserved: 20 });
    w.platform.register(fixedFn('a'));
    w.platform.register(fixedFn('b'));
    assert.throws(() => w.platform.setConcurrency('a', { reserved: 81 }), ConfigError);
    w.platform.setConcurrency('a', { reserved: 50 });
    assert.throws(() => w.platform.setConcurrency('b', { reserved: 31 }), /less than 20 unreserved/);
    assert.throws(() => w.platform.setConcurrency('a', { provisioned: 51 }), /cannot exceed reserved/);
  });

  it('limits how fast one function can add instances (burst)', () => {
    const w = simPlatform();
    w.platform.register(fixedFn('f', { def: { scale: { perWindow: 4, windowMs: 1000 } } }));
    for (let i = 0; i < 6; i++) w.invoke('f');
    for (let i = 0; i < 10; i++) w.invoke('f', {}, {}, 1500);
    w.run();
    const s = w.platform.stats('f');
    assert.equal(s.throttles.burst, 2 + 2, 'first second: 4 new, 2 throttled; 1.5 s later: 4 warm + 4 new, 2 throttled');
    assert.equal(s.instancesCreated, 8);
  });

  it('reserved 0 stops a function completely', () => {
    const w = simPlatform();
    w.platform.register(fixedFn('f', { def: { reserved: 0 } }));
    w.invoke('f');
    assert.equal(w.reports[0].throttleReason, 'function');
  });
});

describe('provisioned concurrency', () => {
  it('serves the first N concurrent requests without a cold start, and bills for being ready', () => {
    const w = simPlatform();
    w.platform.register(fixedFn('f', { def: { memoryMb: 1024 } }));
    w.platform.setConcurrency('f', { provisioned: 2 });
    w.run(10_000);
    for (let i = 0; i < 3; i++) w.invoke('f');
    w.run(10_000);
    const s = w.platform.stats('f');
    assert.equal(s.provisionedStarts, 2);
    assert.equal(s.coldStarts, 1);
    assert.equal(w.reports.filter((r) => r.provisioned).every((r) => r.coldStart === false && r.initBilledMs === 0), true);
    assert.equal(s.provisionedGbSeconds, 2 * 1 * 20, '2 instances x 1 GB x 20 s');
  });

  it('counts provisioned units against the limit even when idle, and never scales them to zero', () => {
    const w = simPlatform({ accountLimit: 10, minUnreserved: 2 });
    w.platform.register(fixedFn('f'));
    w.platform.register(fixedFn('g'));
    w.platform.setConcurrency('f', { reserved: 4, provisioned: 4 });
    w.run(3_600_000);
    assert.equal(w.platform.fn('f').instances.size, 4);
    for (let i = 0; i < 8; i++) w.invoke('g');
    assert.equal(w.reports.filter((r) => r.outcome === 'throttled').length, 2, 'g gets the 6 units f does not hold');
  });

  it('replaces a provisioned instance that timed out, and retires instances when shrunk', () => {
    const w = simPlatform();
    w.platform.register(fixedFn('f', { ioMs: 5000, def: { timeoutMs: 1000 } }));
    w.platform.setConcurrency('f', { provisioned: 2 });
    w.run(5000);
    w.invoke('f');
    w.run(5000);
    assert.equal(w.reports[0].outcome, 'timeout');
    assert.equal(w.platform.fn('f').instances.size, 2, 'replaced');
    w.platform.setConcurrency('f', { provisioned: 0 });
    w.run(5000);
    assert.equal(w.platform.fn('f').instances.size, 0);
  });
});

describe('timeouts, memory, errors, billing', () => {
  it('kills the instance on a timeout: the next call is cold', () => {
    const w = simPlatform();
    let slow = true;
    w.platform.register({ ...fixedFn('f', { def: { timeoutMs: 1000 } }), model: () => ({ cpuMs: 1, ioMs: slow ? 5000 : 10, memMb: 10 }) });
    w.invoke('f');
    w.run(10_000);
    slow = false;
    w.invoke('f');
    w.run(10_000);
    assert.equal(w.reports[0].outcome, 'timeout');
    assert.equal(w.reports[0].billedMs, 1000);
    assert.match(w.reports[0].error, /timed out after 1000 ms/);
    assert.equal(w.reports[1].coldStart, true);
    assert.equal(w.platform.stats('f').destroyed.timeout, 1);
  });

  it('runs out of memory when a module-level leak grows across warm calls', () => {
    const w = simPlatform();
    w.platform.register(fixedFn('f', { memMb: 40, def: { memoryMb: 256, baseMemMb: 70, leakMbPerInvocation: 10 } }));
    for (let i = 0; i < 20; i++) w.invoke('f', {}, {}, i * 1000);
    w.run(60_000);
    const first = w.reports.findIndex((r) => r.outcome === 'oom');
    assert.equal(first, 14, '70 + 15 x 10 + 40 = 260 > 256 on the 15th call');
    assert.equal(w.reports[first + 1].coldStart, true);
  });

  it('runs deferred code only when the handler succeeds', () => {
    const w = simPlatform();
    const done = [];
    w.platform.register(fixedFn('f', { handler: (e, ctx) => {
      ctx.defer(() => done.push(e.n));
      if (e.fail) throw new Error('boom');
    } }));
    w.invoke('f', { n: 1 });
    w.invoke('f', { n: 2, fail: true });
    w.run();
    assert.deepEqual(done, [1]);
    assert.equal(w.reports.find((r) => r.outcome === 'error').error, 'boom');
  });

  it('bills whole milliseconds, init included for on-demand instances', () => {
    const w = simPlatform();
    w.platform.register({ ...fixedFn('f', { def: { memoryMb: 512 } }), initMs: () => 100.2, model: () => ({ cpuMs: 0, ioMs: 20.3, memMb: 1 }) });
    w.invoke('f');
    w.run();
    const s = w.platform.stats('f');
    assert.equal(s.billedMs, 21);
    assert.equal(s.initBilledMs, 101);
    assert.ok(Math.abs(s.gbSeconds - (122 / 1000) * 0.5) < 0.005, 'GB-s = (21 + 101) ms x 0.5 GB');
  });

  it('injected faults fail a share of calls', () => {
    const w = simPlatform();
    w.platform.register(fixedFn('f'));
    w.platform.setFault('f', { errorRate: 1 });
    w.invoke('f');
    w.run();
    assert.equal(w.reports[0].errorType, 'InjectedFault');
  });

  it('writes one REPORT line per invocation with the request id', () => {
    const w = simPlatform({ logs: true });
    w.platform.register(fixedFn('f'));
    const rid = w.platform.invoke('f', {}, { requestId: 'req-abc' });
    w.run();
    const [line] = w.store.find(rid);
    assert.equal(line.msg, 'REPORT');
    assert.equal(line.coldStart, true);
    assert.equal(line.initMs, 200);
  });
});
