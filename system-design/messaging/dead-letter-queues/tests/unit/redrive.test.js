/**
 * Redrive: filters, dry runs, fix-and-replay, rate limit, dedupe, crashes.
 *
 * Author: Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { RedriveJob } from '../../src/redrive.js';
import { REDRIVE } from '../../src/pipeline.js';
import { placeOrder, S, world } from '../helpers.js';

/** A world with `n` poison orders and 1 bug in the DLQ. */
function dlqWorld(n, o = {}) {
  const w = world({ partitions: 8, ...o });
  for (let i = 0; i < n; i++) placeOrder(w, `ord-p${i.toString(36)}`, { poison: true, at: i, warehouse: `w-${i % 8}` });
  w.p.setBug(1, (rec) => rec.key === 'ord-bug' && rec.value.seq === 1);
  placeOrder(w, 'ord-bug', { at: n });
  w.run(10 * S);
  w.p.setBug(null);
  return w;
}

describe('RedriveJob', () => {
  it('a dry run counts what a fix would make valid, and publishes nothing', () => {
    const w = dlqWorld(20);
    const none = new RedriveJob({ pipeline: w.p, dryRun: true, filter: { errorClass: 'SchemaError' }, ratePerSec: Infinity }).start();
    const fixed = new RedriveJob({ pipeline: w.p, dryRun: true, fix: 'rename-qty-to-quantity', filter: { errorClass: 'SchemaError' }, ratePerSec: Infinity }).start();
    w.run(S);
    assert.equal(none.summary().stillInvalid, 20);
    assert.equal(fixed.summary().wouldReplay, 20);
    assert.equal(w.p.broker.size(REDRIVE), 0);
    assert.equal(w.p.dlq.depth, 21);
  });

  it('fix-and-replay with a filter: only the matching entries, then they and their parked events succeed', () => {
    const w = dlqWorld(20);
    const job = new RedriveJob({ pipeline: w.p, fix: 'rename-qty-to-quantity', filter: { kind: 'poison' }, ratePerSec: 100 }).start();
    w.run(10 * S);
    const s = job.summary();
    assert.equal(s.state, 'done');
    assert.equal(s.replayed, 20);
    assert.equal(s.outcomes.succeeded, 20);
    assert.equal(w.p.dlq.depth, 1, 'the bug entry was not touched');
    assert.equal(w.p.dlq.list({}).entries[0].key, 'ord-bug');
    for (let i = 0; i < 20; i++) assert.equal(w.p.downstream.order(`ord-p${i.toString(36)}`).status, 'SHIPPED');
    assert.equal(w.p.downstream.stats.outOfOrder, 0);
    const e = w.p.dlq.get('dlq-000001');
    assert.equal(e.status, 'replayed');
  });

  it('the token bucket paces the replay: 100 entries at 20/s take about 5 s', () => {
    const w = dlqWorld(100);
    const at = [];
    const job = new RedriveJob({ pipeline: w.p, fix: 'rename-qty-to-quantity', filter: { kind: 'poison' }, ratePerSec: 20 }).start();
    const start = w.clock.now();
    w.p.onTerminal = (rec) => {
      if (rec.headers['redrive-of'] && rec.value.seq === 1) at.push(w.clock.now() - start);
    };
    w.run(20 * S);
    assert.equal(job.summary().replayed, 100);
    assert.ok(at[99] >= 4.9 * S && at[99] < 5.2 * S, `last replay at ${at[99]} ms`);
  });

  it('an entry already replaying or replayed is skipped (two jobs never replay the same entry)', () => {
    const w = dlqWorld(10);
    const a = new RedriveJob({ pipeline: w.p, fix: 'rename-qty-to-quantity', filter: { kind: 'poison' }, ratePerSec: Infinity }).start();
    w.run(S);
    const b = new RedriveJob({ pipeline: w.p, fix: 'rename-qty-to-quantity', filter: { kind: 'poison' }, ratePerSec: Infinity }).start();
    w.run(S);
    assert.equal(a.summary().replayed, 10);
    assert.equal(b.summary().replayed, 0);
    assert.equal(b.summary().skippedStatus, 10);
  });

  it('maxMessages replays a sample first', () => {
    const w = dlqWorld(10);
    const job = new RedriveJob({ pipeline: w.p, fix: 'rename-qty-to-quantity', filter: { kind: 'poison' }, ratePerSec: Infinity, maxMessages: 3 }).start();
    w.run(S);
    assert.equal(job.summary().replayed, 3);
    assert.equal(w.p.dlq.depth, 8);
  });

  it('a stack hash filter selects one fingerprint', () => {
    const w = dlqWorld(5);
    const [bug] = w.p.dlq.list({ errorClass: 'TypeError' }).entries;
    const job = new RedriveJob({ pipeline: w.p, filter: { stackHash: bug.error.stackHash }, ratePerSec: Infinity }).start();
    w.run(S);
    assert.equal(job.summary().matched, 1);
    assert.equal(w.p.downstream.order('ord-bug').status, 'SHIPPED', 'the bug was rolled back, so the replay works');
  });

  it('rejects an unknown fix, a bad rate or a bad worker count', () => {
    const w = world();
    assert.throws(() => new RedriveJob({ pipeline: w.p, fix: 'rm -rf' }), RangeError);
    assert.throws(() => new RedriveJob({ pipeline: w.p, ratePerSec: 0 }), RangeError);
    assert.throws(() => new RedriveJob({ pipeline: w.p, workers: 0 }), RangeError);
  });

  it('a replay that fails again reopens its entry with the new error', () => {
    const w = dlqWorld(3, { tiers: [] });
    w.p.downstream.setDown(true);
    const job = new RedriveJob({ pipeline: w.p, fix: 'rename-qty-to-quantity', filter: { kind: 'poison' }, ratePerSec: Infinity }).start();
    w.run(S);
    assert.equal(job.summary().outcomes.failedAgain, 3);
    const e = w.p.dlq.get('dlq-000001');
    assert.equal(e.status, 'open');
    assert.equal(e.redrives, 1);
    assert.equal(e.error.class, 'DownstreamUnavailableError');
    assert.equal(e.attempts.at(-1).where, 'redrive');
  });
});
