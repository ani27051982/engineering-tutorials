/**
 * The pipeline: routing by failure kind, retry tiers, the parking lot and
 * per-key order, the in-place strategy, breakers and pause.
 *
 * Author: Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { createLogger, MemorySink } from '../../src/log.js';
import { DEFAULT_TIERS, REJECTED, tierTopic } from '../../src/pipeline.js';
import { outcomesOf, placeOrder, S, world } from '../helpers.js';

describe('routing by kind (retry topics)', () => {
  it('poison goes to the DLQ at once, after one attempt', () => {
    const w = world();
    placeOrder(w, 'ord-p', { poison: true });
    w.run(10 * S);
    const [e] = w.p.dlq.list({}).entries;
    assert.equal(e.error.kind, 'poison');
    assert.equal(e.attempts.length, 1);
    assert.equal(w.p.stats.retried['5s'], 0);
  });

  it('transient goes through 5s, 1m, 10m and then the DLQ, with the attempt history', () => {
    const w = world();
    w.p.downstream.setWarehouseDown('w-7', true);
    placeOrder(w, 'ord-t', { warehouse: 'w-7' });
    w.run(700 * S);
    const [e] = w.p.dlq.list({}).entries;
    assert.deepEqual(e.attempts.map((a) => a.where), ['orders', 'retry.5s', 'retry.1m', 'retry.10m']);
    assert.ok(e.lastFailureAt - e.firstFailureAt >= 665 * S);
    assert.equal(e.error.kind, 'transient');
    assert.deepEqual(w.p.stats.retried, { '5s': 1, '1m': 1, '10m': 1 });
    assert.equal(w.p.broker.size(tierTopic(DEFAULT_TIERS[0])), 1);
  });

  it('a transient failure that clears succeeds from the tier, then releases what was parked, in order', () => {
    const w = world();
    w.p.downstream.setWarehouseDown('w-5', true);
    placeOrder(w, 'ord-t', { warehouse: 'w-5' });
    w.clock.after(3 * S, () => w.p.downstream.setWarehouseDown('w-5', false));
    w.run(20 * S);
    assert.deepEqual(outcomesOf(w, 'ord-t'), ['1:done', '2:done', '3:done']);
    assert.equal(w.p.downstream.order('ord-t').status, 'SHIPPED');
    assert.equal(w.p.downstream.stats.outOfOrder, 0);
    assert.equal(w.p.stats.parked, 2);
    assert.equal(w.p.heldKeys, 0);
  });

  it('a business error is rejected (no retry, no DLQ) and published to orders.rejected', () => {
    const w = world();
    placeOrder(w, 'ord-oos', { items: [{ sku: 'sku-oos', quantity: 1 }] });
    w.run(10 * S);
    assert.deepEqual(outcomesOf(w, 'ord-oos'), ['1:rejected', '2:rejected', '3:rejected']);
    assert.equal(w.p.broker.size(REJECTED), 3);
    assert.equal(w.p.dlq.depth, 0);
    assert.equal(w.p.stats.retried['5s'], 0);
  });

  it('a bug (TypeError) is dead-lettered at once as unknown, not retried', () => {
    const w = world();
    w.p.setBug(1, (rec) => rec.value.type === 'OrderCreated');
    placeOrder(w, 'ord-b');
    w.run(10 * S);
    const [e] = w.p.dlq.list({}).entries;
    assert.equal(e.error.kind, 'unknown');
    assert.equal(e.error.class, 'TypeError');
    assert.equal(w.p.stats.retried['5s'], 0);
    assert.equal(w.p.parkedNow, 2, 'its later events wait behind it');
  });

  it('an entry dropped by the size limit is logged; its key stays held until it is discarded by id', () => {
    const memory = new MemorySink();
    const w = world({ dlq: { maxEntries: 1 }, logger: createLogger({ sink: memory.sink }) });
    placeOrder(w, 'ord-p1', { poison: true });
    placeOrder(w, 'ord-p2', { poison: true, at: 10 });
    w.run(10 * S);
    const [line, ...rest] = memory.parsed().filter((l) => l.msg === 'dlq entry evicted');
    assert.equal(rest.length, 0);
    assert.equal(line.dlqId, 'dlq-000001');
    assert.equal(line.key, 'ord-p1');
    assert.equal(w.p.holds.get('ord-p1').parked.length, 2, 'strict order: nothing overtakes the evicted head');
    assert.equal(w.p.discard('dlq-000001').status, 'discarded');
    w.run(10 * S);
    assert.equal(w.p.downstream.order('ord-p1').status, 'SHIPPED');
  });

  it('a slow call times out and is retried; the downstream absorbs the duplicate', () => {
    let first = true;
    const w = world({ downstreamOptions: { slowWhen: () => (first ? !(first = false) : false), slowMs: 3 * S } });
    placeOrder(w, 'ord-s');
    w.run(20 * S);
    assert.equal(w.p.stats.timeouts, 1);
    assert.equal(w.p.stats.lateResponses, 1);
    assert.equal(w.p.downstream.stats.duplicates, 1);
    assert.equal(w.p.downstream.order('ord-s').status, 'SHIPPED');
  });
});

describe('head-of-line blocking that retry topics leave', () => {
  it('a partition waits for one attempt per failing message: 1 ms for a 503, the whole timeout for a hanging call', () => {
    const healthyDoneAt = (hangs) => {
      const w = world({ partitions: 1, timeoutMs: S, downstreamOptions: { slowMs: 3 * S, slowWhen: (req) => hangs && req.warehouse === 'w-5' } });
      if (!hangs) w.p.downstream.setWarehouseDown('w-5', true);
      for (let i = 0; i < 10; i++) w.p.publish({ orderId: `ord-t${i}`, type: 'OrderCreated', seq: 1, warehouse: 'w-5', items: [{ sku: 'a', quantity: 1 }] });
      w.p.publish({ orderId: 'ord-ok', type: 'OrderCreated', seq: 1, warehouse: 'w-0', items: [{ sku: 'a', quantity: 1 }] });
      w.run(60 * S);
      return w.log.find((x) => x.key === 'ord-ok').at;
    };
    assert.ok(healthyDoneAt(false) < 100);
    assert.ok(healthyDoneAt(true) >= 10 * S);
  });
});

describe('parking lot', () => {
  it('holds the key while its head is in the DLQ; a discard releases the rest', () => {
    const w = world();
    placeOrder(w, 'ord-p', { poison: true });
    placeOrder(w, 'ord-ok');
    w.run(10 * S);
    const [e] = w.p.dlq.list({}).entries;
    assert.equal(w.p.describe(e).parkedBehind, 2);
    assert.equal(w.p.downstream.order('ord-ok').status, 'SHIPPED', 'other keys are not blocked');
    w.p.discard(e.dlqId);
    w.run(10 * S);
    assert.equal(w.p.parkedNow, 0);
    assert.equal(w.p.downstream.order('ord-p').status, 'SHIPPED', 'availability chosen by the operator: seq 2 and 3 applied without seq 1');
  });

  it("onDeadLetter 'release' lets the later events go at once (availability over order)", () => {
    const w = world({ onDeadLetter: 'release' });
    placeOrder(w, 'ord-p', { poison: true });
    w.run(10 * S);
    assert.equal(w.p.heldKeys, 0);
    assert.equal(w.p.downstream.order('ord-p').lastSeq, 3);
  });

  it('members crash and a new one takes over: the holds and the parking lot survive (kept outside the members)', () => {
    const w = world({ members: 2 });
    w.p.downstream.setWarehouseDown('w-5', true);
    placeOrder(w, 'ord-t', { warehouse: 'w-5' });
    w.run(2 * S);
    assert.equal(w.p.parkedNow, 2);
    w.p.crashMember('main-1');
    w.p.crashMember('main-2');
    w.p.addMember('main-3');
    w.p.downstream.setWarehouseDown('w-5', false);
    w.run(20 * S);
    assert.equal(w.p.downstream.order('ord-t').status, 'SHIPPED');
    assert.equal(w.p.stats.lostParked, 0);
    assert.equal(w.p.downstream.stats.outOfOrder, 0);
  });
});

describe('in-place strategy', () => {
  it('retries where it stands: order kept, but the partition waits', () => {
    const w = world({ strategy: 'in-place', partitions: 1, inPlace: { maxAttempts: 4, baseMs: 1_000, capMs: 8_000, jitter: 'none' } });
    w.p.downstream.setWarehouseDown('w-5', true);
    placeOrder(w, 'ord-t', { warehouse: 'w-5' });
    placeOrder(w, 'ord-ok', { at: 50 });
    w.clock.after(5 * S, () => w.p.downstream.setWarehouseDown('w-5', false));
    w.run(30 * S);
    const ok = w.log.find((x) => x.key === 'ord-ok');
    assert.ok(ok.at >= 5 * S, 'a healthy order waited behind the retries (head-of-line blocking)');
    assert.deepEqual(outcomesOf(w, 'ord-t'), ['1:done', '2:done', '3:done']);
    assert.equal(w.p.stats.inPlaceRetries, 3);
  });
});

describe('breakers and pause', () => {
  it('poison never pauses the consumer (the storm breaker counts only bugs and transient)', () => {
    const w = world({ storm: { pause: true } });
    for (let i = 0; i < 300; i++) placeOrder(w, `ord-p${i}`, { poison: true, at: i * 10 });
    for (let i = 0; i < 300; i++) placeOrder(w, `ord-g${i}`, { at: i * 10 + 5 });
    w.run(30 * S);
    assert.equal(w.p.storm.state, 'closed');
    assert.equal(w.p.dlq.depth, 300);
    assert.ok(w.p.alerts.length >= 1, 'but the DLQ-rate alert fires: someone should look');
  });

  it('a bad deploy opens the storm breaker: messages wait in the log, not in the DLQ', () => {
    const w = world({ storm: { pause: true, cooldownMs: 10 * S } });
    w.p.setBug(0.5);
    for (let i = 0; i < 2_000; i++) placeOrder(w, `ord-${i.toString(36)}`, { at: i * 5 });
    w.run(5 * S);
    assert.equal(w.p.storm.state, 'open');
    const dl = w.p.dlq.depth;
    assert.ok(dl < 200, `only the first burst is dead-lettered (${dl})`);
    assert.ok(w.p.totalLag() > 1_000, 'the rest waits in the log');
    w.p.setBug(null);
    w.run(120 * S);
    assert.equal(w.p.storm.state, 'closed');
    assert.equal(w.p.dlq.depth, dl);
    assert.equal(w.p.totalLag(), 0);
  });

  it('an admin pause stops consumption; resume drains', () => {
    const w = world();
    w.p.pause();
    placeOrder(w, 'ord-1');
    w.run(5 * S);
    assert.equal(w.p.stats.done, 0);
    w.p.resume();
    w.run(5 * S);
    assert.equal(w.p.stats.done, 3);
  });
});
