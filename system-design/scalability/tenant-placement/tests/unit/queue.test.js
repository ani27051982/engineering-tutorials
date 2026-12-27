/** @author Animesh Kumar Dubey */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { Breaker } from '../../src/breaker.js';
import { Random } from '../../src/clock.js';
import { FairQueue } from '../../src/fair-queue.js';
import { Limiter } from '../../src/limiter.js';

/** A queue that writes down who started, and a way to finish jobs in order. */
function queue(options) {
  const started = [];
  const q = new FairQueue({ workers: 1, start: (job) => started.push(job), ...options });
  const offer = (tenant, cost = 1) => q.offer({ tenant, cost });
  const names = () => started.map((j) => j.tenant).join('');
  const finishAll = () => {
    for (let i = 0; i < started.length; i++) q.done(started[i]);
    return names();
  };
  return { q, offer, names, finishAll, started };
}

describe('fair queue', () => {
  it('takes turns between customers, whoever has more requests waiting', () => {
    const t = queue();
    for (let i = 0; i < 6; i++) t.offer('a');
    t.offer('b');
    t.offer('b');
    assert.equal(t.finishAll(), 'ababaaaa');
  });

  it('first come, first served does not', () => {
    const t = queue({ order: 'fifo' });
    for (const x of 'aaaaaabb') t.offer(x);
    assert.equal(t.finishAll(), 'aaaaaabb');
  });

  it('counts work and not requests', () => {
    const t = queue();
    for (let i = 0; i < 3; i++) t.offer('a', 3);
    for (let i = 0; i < 9; i++) t.offer('b', 1);
    assert.equal(t.finishAll().slice(0, 8), 'abbbabbb');
  });

  it('somebody who was away has saved nothing up', () => {
    const t = queue();
    for (let i = 0; i < 50; i++) t.offer('a');
    for (let i = 0; i < 40; i++) t.q.done(t.started[i]);
    for (let i = 0; i < 6; i++) t.offer('b'); // b had nothing for 40 rounds
    const from = t.started.length;
    while (t.started.length < from + 10) t.q.done(t.started.at(-1));
    assert.match(t.names().slice(from), /^(ab|ba){5}/);
  });

  it('a cap holds although workers are free, and others use them', () => {
    const t = queue({ workers: 4, maxRunning: 2 });
    assert.deepEqual([t.offer('a'), t.offer('a'), t.offer('a'), t.offer('b'), t.offer('b'), t.offer('b')], ['started', 'started', 'waiting', 'started', 'started', 'waiting']);
    assert.equal(t.names(), 'aabb');
  });

  it('refuses when the line of a customer or of the server is full', () => {
    const t = queue({ maxQueued: 2, maxWaiting: 3 });
    assert.deepEqual([...'aaaabbb'].map((x) => t.offer(x)), ['started', 'waiting', 'waiting', 'tenant_full', 'waiting', 'server_full', 'server_full']);
  });

  it('a waiting job can be taken out, a running one cannot', () => {
    const t = queue();
    const [running, waiting] = [{ tenant: 'a', cost: 1 }, { tenant: 'b', cost: 1 }];
    t.q.offer(running);
    t.q.offer(waiting);
    assert.equal(t.q.remove(waiting), true);
    assert.equal(t.q.remove(waiting), false);
    assert.equal(t.q.remove(running), false);
    assert.equal(t.q.waiting, 0);
    assert.equal(t.finishAll(), 'a');
  });

  it('a customer who sent one request a while ago has no line any more', () => {
    const t = queue();
    for (let i = 0; i < 1000; i++) {
      t.offer(`t${i}`);
      t.q.done(t.started.at(-1));
    }
    for (let i = 0; i < 3; i++) {
      t.offer('regular');
      t.q.done(t.started.at(-1));
    }
    assert.deepEqual([...t.q.lines.keys()], ['regular']);
  });

  it('random traffic: every accepted job runs once, limits hold, idle workers only without work, customers are forgotten', () => {
    const random = new Random(3);
    for (const order of ['fair', 'fifo']) {
      const q = new FairQueue({ workers: 5, order, maxRunning: 3, maxQueued: 90, maxWaiting: 200, start: (job) => {
        job.runs++;
        running.push(job);
      } });
      const running = [];
      const accepted = [];
      for (let i = 0; i < 20_000; i++) {
        if (random.chance(i < 15_000 ? 0.52 : 0.3)) {
          const job = { tenant: `t${Math.floor(random.next() ** 2 * 8)}`, cost: 1 + random.int(3), runs: 0 };
          if (['started', 'waiting'].includes(q.offer(job))) accepted.push(job);
        } else if (running.length > 0) q.done(running.splice(random.int(running.length), 1)[0]);
        const per = new Map();
        for (const j of running) per.set(j.tenant, (per.get(j.tenant) ?? 0) + 1);
        assert.ok(running.length <= 5 && Math.max(0, ...per.values()) <= 3);
        if (running.length < 5) for (const [tenant, line] of q.lines) assert.ok(line.head === line.jobs.length || per.get(tenant) === 3, 'a worker is idle and somebody waits');
      }
      while (running.length > 0) q.done(running.pop());
      assert.ok(accepted.length > 5000 && accepted.every((j) => j.runs === 1));
      assert.deepEqual([q.running, q.waiting], [0, 0]);
      assert.ok(q.lines.size <= 8);
    }
  });
});

describe('limit per customer', () => {
  const limit = { rate: 10, burst: 3 };

  it('a burst, then the rate', () => {
    const l = new Limiter();
    assert.deepEqual([1, 2, 3, 4].map(() => l.take('a', limit, 0)), [0, 0, 0, 100]);
    assert.equal(l.take('a', limit, 60), 40);
    assert.equal(l.take('a', limit, 100), 0);
    assert.equal(l.take('b', limit, 100), 0, 'everybody has a bucket of their own');
  });

  it('is never fuller than the burst, and time does not run backwards', () => {
    const l = new Limiter();
    l.take('a', limit, 1000);
    assert.deepEqual([1, 2, 3, 4].map(() => l.take('a', limit, 1e9)).filter((w) => w === 0).length, 3);
    assert.ok(l.take('a', limit, 5) > 0);
  });
});

describe('breaker', () => {
  it('opens after failures in a row, lets one probe through, and closes when it answers', () => {
    const b = new Breaker({ failures: 2, pauseMs: 100 });
    b.silent(0);
    b.answered();
    b.silent(1);
    assert.deepEqual([b.open, b.allows(1)], [false, true]);
    b.silent(2);
    assert.deepEqual([b.open, b.allows(3), b.allows(102), b.allows(103)], [true, false, true, false], 'one probe, not two');
    b.answered();
    assert.deepEqual([b.open, b.allows(104)], [false, true]);
  });

  it('a probe that fails keeps it open', () => {
    const b = new Breaker({ failures: 1, pauseMs: 100 });
    b.silent(0);
    assert.equal(b.allows(100), true);
    b.silent(110);
    assert.deepEqual([b.allows(150), b.allows(210)], [false, true]);
  });
});
