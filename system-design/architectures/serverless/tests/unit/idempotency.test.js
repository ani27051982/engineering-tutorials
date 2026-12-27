/**
 * Idempotency: the payment provider's idempotency keys, the conditional
 * claim in the idempotency store, and the four charge modes.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { SimClock } from '../../src/clock.js';
import { CHARGE_MODES, chargeBatchHandler, chargeOne, IdempotencyStore, PaymentClosed, PaymentProvider, refundOne } from '../../src/idempotency.js';
import { RetryableError } from '../../src/platform.js';

/** A handler context whose deferred work runs when `finish()` is called. */
const ctxFor = (requestId) => {
  const deferred = [];
  return { requestId, defer: (fn) => deferred.push(fn), finish: () => deferred.forEach((fn) => fn()) };
};

describe('payment provider', () => {
  it('charges once per idempotency key and replays the first answer', () => {
    const p = new PaymentProvider();
    const a = p.charge({ orderId: 'o1', amountCents: 100, idempotencyKey: 'charge:o1' });
    const b = p.charge({ orderId: 'o1', amountCents: 100, idempotencyKey: 'charge:o1' });
    assert.equal(b.chargeId, a.chargeId);
    assert.equal(b.replayed, true);
    assert.equal(p.stats.charges, 1);
    assert.equal(p.summary().extraCharges, 0);
  });

  it('charges twice without a key', () => {
    const p = new PaymentProvider();
    p.charge({ orderId: 'o1', amountCents: 100 });
    p.charge({ orderId: 'o1', amountCents: 100 });
    assert.deepEqual(p.summary(), { orders: 1, doubleCharged: 1, extraCharges: 1 });
  });
});

describe('idempotency store', () => {
  it('lets one delivery claim a key; others see in progress, then the stored result', () => {
    const clock = new SimClock();
    const s = new IdempotencyStore({ clock });
    assert.equal(s.begin('o1', 'r1').status, 'started');
    assert.equal(s.begin('o1', 'r2').status, 'in_progress');
    s.complete('o1', 'r1', { chargeId: 'ch_1' });
    assert.deepEqual(s.begin('o1', 'r3'), { status: 'completed', result: { chargeId: 'ch_1' } });
  });

  it('lets another delivery take over after the lease runs out (the first one died)', () => {
    const clock = new SimClock();
    const s = new IdempotencyStore({ clock, leaseMs: 1000 });
    s.begin('o1', 'r1');
    clock.run(1001);
    assert.equal(s.begin('o1', 'r2').status, 'started');
    assert.equal(s.stats.leaseTakeovers, 1);
  });

  it('an eventually consistent read can miss a write made less than the lag ago', () => {
    const clock = new SimClock();
    const s = new IdempotencyStore({ clock, replicaLagMs: 100 });
    s.put('o1', { status: 'COMPLETED' });
    assert.equal(s.readEventual('o1'), null);
    clock.run(100);
    assert.equal(s.readEventual('o1').status, 'COMPLETED');
  });
});

describe('charge modes', () => {
  const deps = (mode, clock = new SimClock()) => ({ store: new IdempotencyStore({ clock, replicaLagMs: 50 }), provider: new PaymentProvider(), mode, clock });
  const order = { orderId: 'o1', amountCents: 500 };

  it('store: a second delivery while the first runs is told to retry, not charged', () => {
    const d = deps('store');
    const c1 = ctxFor('r1');
    chargeOne(order, c1, d);
    assert.throws(() => chargeOne(order, ctxFor('r2'), d), RetryableError);
    c1.finish();
    assert.equal(chargeOne(order, ctxFor('r3'), d).replayed, true);
    assert.equal(d.provider.stats.charges, 1);
  });

  it('eventual: two concurrent deliveries both charge (check, then act)', () => {
    const d = deps('eventual');
    chargeOne(order, ctxFor('r1'), d);
    chargeOne(order, ctxFor('r2'), d);
    assert.equal(d.provider.stats.charges, 2);
  });

  it('store: a delivery that died after the charge (never recorded) is charged again after the lease', () => {
    const clock = new SimClock();
    const d = deps('store', clock);
    chargeOne(order, ctxFor('r1'), d); // never finishes: the function timed out after the provider call
    clock.run(20_000);
    chargeOne(order, ctxFor('r2'), d);
    assert.equal(d.provider.stats.charges, 2);
  });

  it('store+key: the same case is absorbed by the provider\'s idempotency key', () => {
    const clock = new SimClock();
    const d = deps('store+key', clock);
    chargeOne(order, ctxFor('r1'), d);
    clock.run(20_000);
    const c = chargeOne(order, ctxFor('r2'), d);
    assert.equal(c.replayed, true);
    assert.equal(d.provider.stats.charges, 1);
  });

  it('the batch handler reports in-progress records as partial batch failures', () => {
    const d = deps('store');
    chargeOne(order, ctxFor('r0'), d);
    const out = chargeBatchHandler(d)({ Records: [{ messageId: 'm1', body: order }, { messageId: 'm2', body: { orderId: 'o2', amountCents: 10 } }] }, ctxFor('r1'));
    assert.deepEqual(out.batchItemFailures, [{ itemIdentifier: 'm1' }]);
    assert.equal(out.charged.length, 1);
  });

  it('the batch handler finishes the record of a cancelled order and still charges its neighbours', () => {
    const d = deps('store+key');
    refundOne({ orderId: 'o1', checkoutId: 'exec-1' }, ctxFor('r0'), d);
    const out = chargeBatchHandler(d)({ Records: [{ messageId: 'm1', body: order }, { messageId: 'm2', body: { orderId: 'o2', amountCents: 10 } }] }, ctxFor('r1'));
    assert.deepEqual(out, { charged: ['ch_000001'], closed: ['o1'], batchItemFailures: [] });
    assert.equal(d.provider.chargesFor('o1'), 0);
  });

  it('rejects a bad order', () => {
    assert.throws(() => chargeOne({ orderId: 'o1', amountCents: -1 }, ctxFor('r'), deps('store')), TypeError);
  });
});

describe('refunds', () => {
  const deps = (mode = 'store+key', clock = new SimClock()) => ({ store: new IdempotencyStore({ clock, replicaLagMs: 0 }), provider: new PaymentProvider(), mode, clock });
  const order = { orderId: 'o1', amountCents: 500, checkoutId: 'exec-1' };

  for (const mode of CHARGE_MODES) {
    it(`${mode}: after a refund no delivery can charge the order, or be told that it is paid`, () => {
      const d = deps(mode);
      const c = ctxFor('r1');
      chargeOne(order, c, d);
      c.finish();
      assert.equal(refundOne(order, ctxFor('r2'), d).refundedCents, 500);
      assert.throws(() => chargeOne(order, ctxFor('r3'), d), PaymentClosed);
      assert.equal(d.provider.stats.charges, 1);
      assert.equal(d.provider.refundsFor('o1'), 1);
    });
  }

  it('pays back once however often it runs, and nothing when the card was never charged', () => {
    const d = deps();
    chargeOne(order, ctxFor('r1'), d); // timed out: never recorded in the store
    const [a, b] = [refundOne(order, ctxFor('r2'), d), refundOne(order, ctxFor('r3'), d)];
    assert.deepEqual([a.refundedCents, a.replayed, b.refundedCents, b.replayed], [500, false, 500, true]);
    assert.deepEqual([d.provider.stats.refunds, d.provider.stats.refundedCents], [1, 500]);
    assert.equal(refundOne({ orderId: 'o2', checkoutId: 'exec-2' }, ctxFor('r4'), d).refundedCents, 0);
    assert.equal(d.provider.stats.refunds, 1);
  });

  it('a charge that finishes late cannot reopen a closed order', () => {
    const d = deps();
    const late = ctxFor('r1');
    chargeOne(order, late, d);
    refundOne(order, ctxFor('r2'), d);
    late.finish(); // the handler of the first delivery gets to its last line only now
    assert.equal(d.store.begin('o1', 'r3').status, 'closed');
  });

  it('takes back only what this checkout charged: a second payment for the order stays, and the order stays open', () => {
    const d = deps('naive');
    chargeOne({ orderId: 'o1', amountCents: 500 }, ctxFor('r1'), d); // through the payments queue
    chargeOne(order, ctxFor('r2'), d); // charged again by the checkout
    const r = refundOne(order, ctxFor('r3'), d);
    assert.deepEqual([r.refundedCents, r.closed], [500, false]);
    assert.deepEqual(d.provider.charges.map((c) => [c.checkoutId, c.refunded]), [[null, false], ['exec-1', true]]);
  });

  it('needs an order id', () => {
    assert.throws(() => refundOne({}, ctxFor('r'), deps()), TypeError);
  });
});
