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
    const sample = { pipeline: w.p, fix: 'rename-qty-to-quantity', filter: { kind: 'poison' }, ratePerSec: Infinity, maxMessages: 3 };
    const dry = new RedriveJob({ ...sample, dryRun: true }).start();
    w.run(S);
    assert.equal(dry.summary().wouldReplay, 3, 'the dry run promises what the real run does');
    const job = new RedriveJob(sample).start();
    w.run(S);
    assert.equal(job.summary().replayed, 3);
    assert.equal(w.p.dlq.depth, 8);
  });

  it('maxMessages holds at a finite rate too, when every partition waits for a token', () => {
    const w = dlqWorld(200);
    const job = new RedriveJob({ pipeline: w.p, fix: 'rename-qty-to-quantity', filter: { kind: 'poison' }, ratePerSec: 50, maxMessages: 10 }).start();
    w.run(30 * S);
    assert.equal(job.summary().state, 'done');
    assert.equal(job.summary().replayed, 10);
    assert.equal(w.p.dlq.depth, 191);
  });

  it('a dry run counts a producer duplicate and leaves it in the DLQ', () => {
    const w = world({ parking: false });
    const ev = { orderId: 'ord-twice', type: 'OrderCreated', seq: 1, warehouse: 'w-0', items: [{ sku: 'a', qty: 1 }] };
    w.p.publish(ev, { messageId: 'msg-twice' });
    w.p.publish(ev, { messageId: 'msg-twice' });
    w.run(S);
    const job = new RedriveJob({ pipeline: w.p, fix: 'rename-qty-to-quantity', ratePerSec: Infinity, dryRun: true }).start();
    w.run(S);
    assert.equal(job.summary().wouldReplay, 1);
    assert.equal(job.summary().deduped, 1);
    assert.equal(w.p.dlq.depth, 2);
  });

  it('a worker that crashes between two commits: the others replay its uncommitted entries again, and each effect happens once', () => {
    const w = dlqWorld(100);
    w.p.downstream.setDown(true); // the replays wait in the 5 s tier, so their entries are still open after the crash
    w.clock.after(3 * S, () => w.p.downstream.setDown(false));
    const job = new RedriveJob({ pipeline: w.p, fix: 'rename-qty-to-quantity', filter: { kind: 'poison' }, ratePerSec: 100, workers: 2, commitEvery: 50 }).start();
    w.run(500);
    const before = job.summary().replayed;
    assert.ok(before > 0 && before < 100);
    job.crashWorker(`${job.id}-w2`);
    assert.equal(w.p.dlq.list({ status: 'replaying' }).total, 0, 'nothing was committed, so nothing is marked');
    w.run(60 * S);
    const s = job.summary();
    assert.equal(s.state, 'done');
    assert.equal(s.crashes, 1);
    assert.equal(s.replayedAgain, before);
    assert.equal(s.replayed, 100 + before);
    assert.equal(s.outcomes.succeeded, 100);
    assert.equal(w.p.downstream.stats.duplicates, before, 'the idempotency key absorbs the second copies');
    assert.equal(w.p.dlq.depth, 1);
  });

  it('a replay that ends in a business rejection closes its entry', () => {
    const w = world();
    placeOrder(w, 'ord-r', { items: [{ sku: 'sku-oos', qty: 1 }] });
    w.run(S);
    const job = new RedriveJob({ pipeline: w.p, fix: 'rename-qty-to-quantity', ratePerSec: 50 }).start();
    w.run(5 * S);
    assert.equal(job.summary().outcomes.rejected, 1);
    assert.equal(w.p.dlq.get('dlq-000001').status, 'replayed', 'it got its answer: there is nothing left to replay');
    assert.equal(w.p.heldKeys, 0);
  });

  it('an entry whose replay is on its way cannot be discarded', () => {
    const w = dlqWorld(2, { partitions: 1 });
    new RedriveJob({ pipeline: w.p, fix: 'rename-qty-to-quantity', filter: { kind: 'poison' }, ratePerSec: 1 }).start(); // the 2nd waits for a token, so nothing is committed yet
    assert.equal(w.p.dlq.get('dlq-000001').status, 'open');
    assert.equal(w.p.discard('dlq-000001'), undefined, 'a discard would release its later events in front of it');
    w.run(10 * S);
    assert.equal(w.p.downstream.stats.outOfOrder, 0);
    assert.equal(w.p.downstream.order('ord-p0').status, 'SHIPPED');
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
    assert.deepEqual(e.payload.items, [{ sku: 'sku-1', qty: 2 }], 'the original payload is kept: the fix is applied again next time');
  });
});
