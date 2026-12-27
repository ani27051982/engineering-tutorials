/**
 * Named bug regressions: each test plays a mistake a real dead-letter
 * design makes, shows the damage, then shows the fix holding. The name
 * says the bug; the assertions say what the fix guarantees.
 *
 * Author: Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { partitionFor } from '../../src/broker.js';
import { mulberry32, SimClock } from '../../src/clock.js';
import { RedriveJob } from '../../src/redrive.js';
import { runConsumers, VisibilityQueue } from '../../src/visibility.js';
import { placeOrder, S, world } from '../helpers.js';

describe('bug regressions', () => {
  it('bug_poison_message_blocks_partition_with_in_place_retry', () => {
    const run = (o) => {
      const w = world({ partitions: 1, ...o });
      placeOrder(w, 'ord-poison', { poison: true });
      for (let i = 0; i < 20; i++) placeOrder(w, `ord-g${i}`, { at: 10 + i * 10 });
      w.run(60 * S);
      return Math.max(...w.log.filter((x) => x.key.startsWith('ord-g') && x.seq === 1).map((x) => x.at));
    };
    const blocked = run({ strategy: 'in-place', classifyErrors: false, inPlace: { maxAttempts: 4, baseMs: 1_000, capMs: 8_000, jitter: 'none' } });
    const fixed = run({});
    assert.ok(blocked > 7 * S, `the poison message held the partition for ${blocked} ms`);
    assert.ok(fixed < 1 * S, 'classified: poison goes to the DLQ at once');
  });

  it('bug_retry_topic_breaks_per_key_order_without_parking_lot', () => {
    const run = (parking) => {
      const w = world({ parking });
      w.p.downstream.failWhen = (req) => req.orderId === 'ord-a' && req.seq === 1 && w.clock.now() < 3 * S;
      placeOrder(w, 'ord-a', { gapMs: 500 });
      w.run(30 * S);
      return w.p.downstream;
    };
    const broken = run(false);
    assert.equal(broken.order('ord-a').status, 'CREATED', 'the late OrderCreated moved a shipped order back');
    assert.ok(broken.stats.outOfOrder > 0 && broken.stats.staleOverwrites > 0);
    const fixed = run(true);
    assert.equal(fixed.order('ord-a').status, 'SHIPPED');
    assert.equal(fixed.stats.outOfOrder, 0);
  });

  it('bug_in_memory_parking_lot_loses_messages_on_crash', () => {
    const run = (durableHolds) => {
      const w = world({ partitions: 1, durableHolds });
      w.p.downstream.setWarehouseDown('w-5', true);
      placeOrder(w, 'ord-a', { warehouse: 'w-5' });
      w.run(2 * S);
      w.p.crashMember('main-1');
      w.p.addMember('main-2');
      w.p.downstream.setWarehouseDown('w-5', false);
      w.run(120 * S);
      return w.p;
    };
    const lost = run(false);
    assert.equal(lost.stats.lostParked, 2);
    assert.equal(lost.downstream.order('ord-a').lastSeq, 1, 'OrderPaid and OrderShipped are gone');
    const kept = run(true);
    assert.equal(kept.stats.lostParked, 0);
    assert.equal(kept.downstream.order('ord-a').status, 'SHIPPED');
  });

  it('bug_visibility_timeout_shorter_than_work_dead_letters_good_message', () => {
    const run = (o) => {
      const clock = new SimClock();
      const q = new VisibilityQueue({ clock, visibilityTimeoutMs: 30 * S, maxReceiveCount: 3 });
      q.send('good', 45 * S);
      const r = runConsumers({ clock, queue: q, consumers: 4, work: (ms) => ms, untilMs: 300 * S, ...o });
      clock.run(300 * S);
      return { q, effects: r.effects.get('good') ?? 0 };
    };
    const bad = run({});
    assert.equal(bad.q.dlq.length, 1, 'a good message reached the DLQ');
    assert.ok(bad.effects > 1, 'and its effect happened more than once');
    const fixed = run({ heartbeatMs: 10 * S });
    assert.equal(fixed.q.dlq.length, 0);
    assert.equal(fixed.effects, 1);
  });

  it('bug_redrive_without_rate_limit_overloads_downstream', () => {
    const run = (ratePerSec) => {
      const w = world({ partitions: 8, downstreamOptions: { capacityPerSec: 500 } });
      for (let i = 0; i < 1_500; i++) placeOrder(w, `ord-p${i.toString(36)}`, { poison: true, at: i, gapMs: 1, warehouse: `w-${i % 8}` });
      w.run(5 * S);
      new RedriveJob({ pipeline: w.p, fix: 'rename-qty-to-quantity', ratePerSec }).start();
      w.run(900 * S);
      return w.p;
    };
    const flood = run(Infinity);
    assert.ok(flood.downstream.stats.overloaded > 1_000);
    assert.ok(flood.dlq.depth > 0, 'replays failed again and went back to the DLQ');
    const paced = run(100);
    assert.equal(paced.downstream.stats.overloaded, 0);
    assert.equal(paced.dlq.depth, 0);
  });

  it('bug_replay_without_idempotency_ships_twice', () => {
    const run = (idempotent) => {
      const w = world({ tiers: [], downstreamOptions: { idempotent, slowWhen: (req) => req.type === 'OrderShipped' && req.orderId === 'ord-a' && w.clock.now() < 5 * S, slowMs: 3 * S } });
      placeOrder(w, 'ord-a');
      w.run(10 * S);
      assert.equal(w.p.dlq.depth, 1, 'timed out: dead-lettered, but the shipment happened');
      new RedriveJob({ pipeline: w.p, ratePerSec: Infinity }).start();
      w.run(10 * S);
      return w.p.downstream;
    };
    assert.equal(run(false).stats.doubleShipments, 1);
    const fixed = run(true);
    assert.equal(fixed.stats.doubleShipments, 0);
    assert.equal(fixed.stats.duplicates, 1);
  });

  it('bug_redrive_dedupe_by_idempotency_key_when_a_producer_wrote_twice', () => {
    const w = world({ parking: false });
    const ev = { orderId: 'ord-twice', type: 'OrderCreated', seq: 1, warehouse: 'w-0', items: [{ sku: 'a', qty: 1 }] };
    w.p.publish(ev, { messageId: 'msg-twice' });
    w.p.publish(ev, { messageId: 'msg-twice' });
    w.run(5 * S);
    assert.equal(w.p.dlq.depth, 2);
    const job = new RedriveJob({ pipeline: w.p, fix: 'rename-qty-to-quantity', ratePerSec: Infinity }).start();
    w.run(5 * S);
    assert.equal(job.summary().replayed, 1);
    assert.equal(job.summary().deduped, 1);
    assert.equal(w.p.downstream.stats.effects, 1);
    assert.equal(w.p.dlq.depth, 0);
  });

  it('bug_retry_without_jitter_synchronises_clients', () => {
    const peakAfter = (jitter) => {
      const clock = new SimClock();
      const rand = mulberry32(3);
      const slots = new Map();
      const call = (attempt, prev) => {
        const t = clock.now();
        if (t >= 10 * S) {
          const s = Math.floor(t / 100);
          slots.set(s, (slots.get(s) ?? 0) + 1);
          return;
        }
        const d = jitter === 'none' ? Math.min(10 * S, 100 * 2 ** (attempt - 1)) : rand() * Math.min(10 * S, 100 * 2 ** (attempt - 1));
        clock.after(d, () => call(attempt + 1, d));
      };
      for (let i = 0; i < 1_000; i++) clock.after(0, () => call(1, 100));
      clock.run();
      return Math.max(...slots.values());
    };
    assert.equal(peakAfter('none'), 1_000, 'every client retries in the same 100 ms');
    assert.ok(peakAfter('full') < 100, 'full jitter spreads them');
  });

  it('bug_dlq_storm_fills_dlq_without_breaker', () => {
    const run = (pause) => {
      const w = world({ partitions: 8, storm: { pause, cooldownMs: 20 * S }, dlq: { maxEntries: 1_000 } });
      w.p.setBug(0.4);
      for (let i = 0; i < 5_000; i++) placeOrder(w, `ord-${i.toString(36)}`, { at: i * 2, warehouse: `w-${i % 8}` });
      w.clock.after(10 * S, () => w.p.setBug(null));
      w.run(200 * S);
      return w.p;
    };
    const flooded = run(false);
    assert.ok(flooded.dlq.stats.evicted > 0, 'the size limit dropped evidence');
    const fixed = run(true);
    assert.equal(fixed.dlq.stats.evicted, 0);
    assert.ok(fixed.dlq.stats.added < flooded.dlq.stats.added / 5);
    assert.equal(fixed.totalLag(), 0, 'paused messages were processed after the rollback');
  });

  it('bug_poison_burst_pauses_consumer', () => {
    const w = world({ partitions: 8, storm: { pause: true } });
    for (let i = 0; i < 2_000; i++) placeOrder(w, `ord-${i.toString(36)}`, { poison: i % 2 === 0, at: i * 2, warehouse: `w-${i % 8}` });
    w.run(60 * S);
    assert.equal(w.p.storm.stats.opened, 0, 'a burst of bad data must not stop good data: poison skips the storm breaker');
    assert.equal(w.p.dlq.depth, 1_000);
    assert.equal(w.p.downstream.stats.effects, 3_000);
  });

  it('bug_business_error_retried_as_transient', () => {
    const naive = world({ classifyErrors: false });
    placeOrder(naive, 'ord-oos', { items: [{ sku: 'sku-oos', quantity: 1 }] });
    naive.run(700 * S);
    assert.equal(naive.p.stats.retried['10m'] > 0, true, 'a business rule retried for 11 minutes');
    assert.ok(naive.p.dlq.depth > 0, 'and a business outcome ends up in the DLQ for a human');
    const fixed = world();
    placeOrder(fixed, 'ord-oos', { items: [{ sku: 'sku-oos', quantity: 1 }] });
    fixed.run(10 * S);
    assert.equal(fixed.p.stats.retried['5s'], 0);
    assert.equal(fixed.p.stats.rejected, 3);
    assert.equal(fixed.p.dlq.depth, 0);
  });

  it('bug_failed_replay_creates_a_second_dlq_entry', () => {
    const w = world({ tiers: [] });
    placeOrder(w, 'ord-p', { poison: true });
    w.run(5 * S);
    const noFix = new RedriveJob({ pipeline: w.p, ratePerSec: Infinity }).start();
    w.run(5 * S);
    assert.equal(noFix.summary().stillInvalid, 1, 'replaying poison without a fix is refused, not published');
    w.p.downstream.setDown(true);
    new RedriveJob({ pipeline: w.p, fix: 'rename-qty-to-quantity', ratePerSec: Infinity }).start();
    w.run(5 * S);
    assert.equal(w.p.dlq.stats.added, 1, 'one entry per message, however many times it is replayed');
    const e = w.p.dlq.get('dlq-000001');
    assert.equal(e.redrives, 1);
    assert.equal(e.error.class, 'DownstreamUnavailableError', 'with the latest error and the whole attempt history');
    assert.deepEqual(e.attempts.map((x) => x.where), ['orders', 'redrive']);
    assert.equal(w.p.dlq.depth, 1);
  });

  it('bug_paced_replay_that_fails_again_is_lost_as_replaying', () => {
    // At a finite rate the replays fail while the redrive worker still waits
    // for tokens; its commit must not mark those reopened entries `replaying`.
    const w = world({ partitions: 1 });
    w.p.setBug(1);
    for (let i = 0; i < 30; i++) placeOrder(w, `ord-b${i}`);
    w.run(5 * S);
    assert.equal(w.p.dlq.depth, 30);
    const early = new RedriveJob({ pipeline: w.p, ratePerSec: 50 }).start(); // before the rollback: every replay fails
    w.run(60 * S);
    assert.equal(early.summary().outcomes.failedAgain, 30);
    assert.equal(w.p.dlq.depth, 30, 'every failed replay is an open entry again');
    w.p.setBug(null);
    const late = new RedriveJob({ pipeline: w.p, ratePerSec: 50 }).start();
    w.run(60 * S);
    assert.equal(late.summary().replayed, 30);
    assert.equal(w.p.heldKeys, 0);
    assert.equal(w.p.downstream.stats.effects, 90);
  });

  it('bug_two_running_jobs_replay_the_same_entry', () => {
    const w = world({ partitions: 8 });
    for (let i = 0; i < 200; i++) placeOrder(w, `ord-p${i}`, { poison: true, gapMs: 1 });
    w.run(5 * S);
    const jobs = [1, 2].map(() => new RedriveJob({ pipeline: w.p, fix: 'rename-qty-to-quantity', ratePerSec: 50 }).start());
    w.run(60 * S);
    const [a, b] = jobs.map((j) => j.summary());
    assert.equal(a.state, 'done');
    assert.equal(b.state, 'done');
    assert.equal(a.replayed + b.replayed, 200, 'side by side, each entry goes to one of the two jobs');
    assert.equal(w.p.downstream.stats.duplicates, 0);
    assert.equal(w.p.dlq.depth, 0);
    assert.equal(w.p.dlq.claims.size, 0, 'no claim outlives its replay');
  });

  it('bug_redrive_spends_the_probe_budget_of_a_half_open_breaker', () => {
    for (const dryRun of [true, false]) {
      const w = world({ partitions: 8, downstreamBreaker: {} });
      for (let i = 0; i < 100; i++) placeOrder(w, `ord-p${i}`, { poison: true, gapMs: 1 });
      w.run(S);
      w.p.downstream.setDown(true);
      for (let i = 0; i < 100; i++) placeOrder(w, `ord-g${i}`, { gapMs: 1 });
      w.run(S);
      assert.equal(w.p.dsBreaker.state, 'open');
      const job = new RedriveJob({ pipeline: w.p, fix: 'rename-qty-to-quantity', ratePerSec: 50, dryRun }).start();
      w.p.downstream.setDown(false);
      for (let i = 0; i < 100; i++) placeOrder(w, `ord-h${i}`, { at: 60 * S + i * 100 });
      w.run(1_000 * S);
      assert.equal(w.p.dsBreaker.state, 'closed', `the outage is over, so the breaker closes (dry run: ${dryRun})`);
      assert.equal(w.p.totalLag(), 0);
      assert.equal(job.summary().state, 'done');
    }
  });

  it('bug_refunded_probe_token_wakes_nobody', () => {
    // One partition has a single record, and it times out: its probe token
    // comes back when no other record of that partition can use it. The
    // workers of the other partition, stopped at a budget of 0, must hear of it.
    const ids = (p, n) => Array.from({ length: 2_000 }, (_, i) => `ord-x${i}`).filter((id) => partitionFor(id, 2) === p).slice(0, n);
    const [slow] = ids(0, 1);
    const w = world({ partitions: 2, storm: { pause: true, cooldownMs: 10 * S }, downstreamOptions: { slowMs: 3 * S, slowWhen: (req) => req.orderId === slow } });
    for (let i = 0; i < 60; i++) w.p.storm.record(true);
    assert.equal(w.p.storm.state, 'open');
    for (const id of [slow, ...ids(1, 200)]) w.p.publish({ orderId: id, type: 'OrderCreated', seq: 1, warehouse: 'w-0', items: [{ sku: 'a', quantity: 1 }] });
    w.run(13 * S);
    assert.equal(w.p.storm.state, 'closed', 'closed about 1 s (the timeout) after it went half open, not a retry tier later');
    assert.equal(w.p.stats.done, 200);
  });
});
