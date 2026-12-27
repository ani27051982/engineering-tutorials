/**
 * Crash windows, busy stores and slow orchestrators: one test per bug
 * found in review. Each one checks the books afterwards: every unit is
 * available or belongs to an order, every authorization belongs to an
 * order or is voided, every once-per-customer use belongs to an order.
 * All on virtual clocks.
 *
 * Author: Animesh Kumar Dubey
 */

import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { mk } from '../../scripts/scenarios.js';
import { CheckoutService } from '../../src/checkout.js';
import { SimClock } from '../../src/clock.js';
import { CircuitBreaker, PaymentGateway, PaymentProvider } from '../../src/payments.js';
import { settle, StoreError } from '../../src/store.js';

const NY = { region: 'NY', zip: '10001' };
const MINUTE = 60_000;

function start(env, userId, key, lines, extra = {}) {
  for (const [sku, qty] of lines) env.s((cb) => env.shop.carts.add({ userId }, sku, qty, cb));
  return again(env, userId, key, extra);
}
const again = (env, userId, key, extra = {}) => env.t((cb) => env.shop.checkout.start({ userId, idempotencyKey: key, address: NY, ...extra }, cb));
const pay = (env, st, userId = 'u') => env.t((cb) => env.shop.checkout.pay({ checkoutId: st.checkoutId, userId }, cb));
const state = (env, st, userId = 'u') => env.s((cb) => env.shop.checkout.status(userId, st.checkoutId, cb)).state;
const background = (env, ms) => {
  env.shop.startBackground(1000);
  env.later(ms);
  env.shop.stopBackground();
};

/** The orchestrator dies once, right after `step`. */
const dieAfter = (step) => {
  let died = false;
  return (s) => s === step && !died && (died = true);
};

/** The next write (or read) of a key with this prefix finds its partition overloaded, `times` times after `skip`. */
function busy(store, prefix, { skip = 0, times = 1 } = {}) {
  let n = 0;
  for (const op of ['update', 'put', 'get']) {
    const real = store[op].bind(store);
    store[op] = (key, ...args) => {
      if (!key.startsWith(prefix) || n++ < skip || n > skip + times) return real(key, ...args);
      store.clock.after(1, () => args.at(-1)(new StoreError('BUSY', 'test')));
      return undefined;
    };
  }
}

/** Another instance of the orchestrator, with the same stores and the same index of open sagas. */
function secondInstance(env) {
  const c = new CheckoutService({ shop: env.shop, options: env.shop.options });
  c.open = env.shop.checkout.open;
  return c;
}

/** Nothing sold, held, charged or used up by a checkout that made no order. */
function assertNothingLeft(env, sku) {
  const t = env.shop.inventory.totals(sku);
  assert.equal(env.shop.orders.stats.created, 0, 'no order');
  assert.deepEqual({ committed: t.committed, held: t.held, sold: t.sold, available: t.available }, { committed: 0, held: 0, sold: 0, available: t.initial });
  assert.equal(env.shop.payments.openHolds().count, 0, 'no money held');
  assert.equal(env.shop.promoLedger.uses('WELCOME5', 'u'), 0, 'the code is not used up');
}

describe('regression: crash windows of the saga', () => {
  for (const step of ['hold_promos', 'authorize', 'commit_stock']) {
    it(`bug_crash_between_log_writes_leaks_what_the_log_does_not_show (dies after ${step})`, () => {
      const env = mk({ crashAfterStep: dieAfter(step) });
      const st = start(env, 'u', 'key-00001', [['sku-cap', 2]], { promoCodes: ['WELCOME5'] });
      assert.equal(pay(env, st).error, 'CRASHED');
      background(env, 2 * MINUTE);
      assert.equal(state(env, st), 'failed');
      assertNothingLeft(env, 'sku-cap');
      assert.equal(env.shop.checkout.stats.recovered, 1);
      assert.equal(pay(env, start(env, 'u', 'key-00002', [], { promoCodes: ['WELCOME5'] })).state, 'confirmed', 'the shopper can buy again, with the code');
    });
  }

  it('bug_crashed_start_blocks_its_key_for_ever', () => {
    const env = mk({ crashAfterStep: dieAfter('reserve_stock') });
    assert.equal(start(env, 'u', 'key-00001', [['sku-flash', 1]]).error, 'CRASHED');
    assert.equal(again(env, 'u', 'key-00001').error, 'IN_PROGRESS', 'it may still be running');
    env.later(31_000);
    const st = again(env, 'u', 'key-00001');
    assert.equal(st.state, 'reserved', 'after 30 s the same key takes the checkout over');
    assert.equal(pay(env, st).state, 'confirmed');
    background(env, 16 * MINUTE); // the hold of the attempt that died ends with its TTL
    const t = env.shop.inventory.totals('sku-flash');
    assert.deepEqual([t.committed, t.held, t.available], [1, 0, t.initial - 1]);
  });

  it('bug_recovery_forgets_the_retry_key_at_the_second_processor', () => {
    const env = mk();
    const st = start(env, 'u', 'key-00001', [['sku-cap', 1]]);
    // A is down, B fails once and authorizes the retry; the orchestrator dies before it hears.
    let calls = 0;
    env.shop.providers[0].faults = () => ({ mode: env.clock.now() < 10_000 ? 'error' : 'ok' });
    env.shop.providers[1].faults = () => ({ mode: calls++ === 0 ? 'error' : 'ok' });
    const real = env.shop.payments.authorize.bind(env.shop.payments);
    env.shop.payments.authorize = (req) => real(req, () => {});
    env.shop.checkout.pay({ checkoutId: st.checkoutId, userId: 'u' }, () => {});
    env.later(31_000);
    assert.equal(env.shop.payments.openHolds().count, 1);
    secondInstance(env).recover();
    env.later(10_000);
    assertNothingLeft(env, 'sku-cap');
  });

  it('bug_recovery_starts_again_on_a_saga_it_is_already_finishing', () => {
    const env = mk({ crashAfterStep: dieAfter('authorize') });
    const st = start(env, 'u', 'key-00001', [['sku-cap', 1]]);
    pay(env, st);
    const A = env.shop.providers[0];
    A.faults = () => ({ mode: 'lost-request' }); // down for ten minutes: the void has to wait
    background(env, 10 * MINUTE);
    assert.equal(env.shop.checkout.stats.recovered, 1);
    assert.equal(env.shop.payments.stats.voids, 1, 'one void loop, not one per sweep');
    A.faults = () => ({ mode: 'ok' });
    env.later(MINUTE);
    assert.equal(state(env, st), 'failed');
    assertNothingLeft(env, 'sku-cap');
  });
});

describe('regression: an orchestrator that is slow, not dead', () => {
  const slow = (env, during) => {
    const st = start(env, 'u', 'key-00001', [['sku-cap', 2]], { promoCodes: ['WELCOME5'] });
    let answer;
    env.shop.checkout.pay({ checkoutId: st.checkoutId, userId: 'u' }, (err, r) => {
      answer = err?.code ?? r.state;
    });
    env.later(during);
    secondInstance(env).recover(); // another instance thinks it died
    env.later(5 * MINUTE);
    assert.equal(state(env, st), 'failed');
    assert.equal(env.shop.fulfilment.stats.shipped, 0, 'nothing ships unpaid');
    assertNothingLeft(env, 'sku-cap');
    assert.equal(answer, 'PAYMENT_UNKNOWN');
  };

  it('bug_slow_orchestrator_ships_an_order_recovery_has_voided (waiting for the processor)', () => {
    slow(mk({ paymentTimeoutMs: MINUTE, shipDelayMs: 1000 }, { payMs: () => 35_000 }), 31_000);
  });

  it('bug_slow_orchestrator_ships_an_order_recovery_has_voided (paused before the order is written)', () => {
    const env = mk({ shipDelayMs: 1000 });
    const real = env.shop.orders.create.bind(env.shop.orders);
    env.shop.orders.create = (order, cb) => env.clock.after(40_000, () => real(order, cb));
    slow(env, 31_000);
  });

  it('its own recovery job leaves a running checkout alone', () => {
    const env = mk({ paymentTimeoutMs: MINUTE, shipDelayMs: 1000 }, { payMs: () => 35_000 });
    const st = start(env, 'u', 'key-00001', [['sku-cap', 1]]);
    env.shop.checkout.pay({ checkoutId: st.checkoutId, userId: 'u' }, () => {});
    background(env, 5 * MINUTE);
    assert.equal(state(env, st), 'done');
    assert.equal(env.shop.fulfilment.stats.captured, 1);
  });

  it('a start slower than its own retry gives its holds back', () => {
    const env = mk();
    env.s((cb) => env.shop.carts.add({ userId: 'u' }, 'sku-cap', 1, cb));
    const real = env.shop.inventory.reserve.bind(env.shop.inventory);
    let n = 0;
    env.shop.inventory.reserve = (key, shipments, cb) => real(key, shipments, (err, r) => env.clock.after(n++ === 0 ? 40_000 : 0, () => cb(err, r)));
    let first;
    env.shop.checkout.start({ userId: 'u', idempotencyKey: 'key-00001', address: NY }, (err) => {
      first = err?.code;
    });
    env.later(35_000);
    assert.equal(again(env, 'u', 'key-00001').state, 'reserved');
    env.later(10_000);
    assert.equal(first, 'IN_PROGRESS');
    assert.equal(env.shop.inventory.totals('sku-cap').held, 1, 'only the holds of the attempt that counts');
  });

  it('a start slower than its own retry does not give back the unit that the retry has bought', () => {
    let calls = 0; // the first attempt waits 40 s for the tax service, then finds the last unit gone
    const env = mk({ stock: [['sku-flash', 'w-central', 1, 1]] }, { taxMs: () => (calls++ === 0 ? 40_000 : 5) });
    env.s((cb) => env.shop.carts.add({ userId: 'u' }, 'sku-flash', 1, cb));
    let first;
    env.shop.checkout.start({ userId: 'u', idempotencyKey: 'key-00001', address: NY }, (err) => {
      first = err?.code;
    });
    env.later(31_000);
    assert.equal(pay(env, again(env, 'u', 'key-00001')).state, 'confirmed');
    env.later(20_000);
    assert.equal(first, 'OUT_OF_STOCK');
    env.shop.inventory.stock('sku-flash', 'w-central', 10); // new stock: the limit still counts the bought unit
    assert.equal(start(env, 'u', 'key-00002', [['sku-flash', 1]]).error, 'PURCHASE_LIMIT');
  });
});

describe('regression: a store that answers BUSY', () => {
  it('bug_busy_start_is_replayed_for_ever', () => {
    const env = mk();
    busy(env.shop.stores.inventory, 'stock:');
    assert.equal(start(env, 'u', 'key-00001', [['sku-cap', 1]]).error, 'BUSY');
    const st = again(env, 'u', 'key-00001');
    assert.equal(st.state, 'reserved', 'BUSY says "try again", so the same key must try again');
    assert.equal(st.replay, undefined);
    assert.equal(again(env, 'u', 'key-00001').orderId, st.orderId);
    assert.equal(env.shop.inventory.totals('sku-cap').held, 1);
  });

  it('bug_order_written_but_log_write_busy_voids_the_payment', () => {
    const env = mk({ shipDelayMs: 1000 });
    const st = start(env, 'u', 'key-00001', [['sku-cap', 2]]);
    busy(env.shop.stores.checkouts, 'chk:', { skip: 2 }); // the claim, the authorization, then the write after the order
    assert.equal(pay(env, st).state, 'confirmed');
    env.later(MINUTE);
    const f = env.shop.fulfilment.stats;
    assert.deepEqual([f.shipped, f.captured, env.shop.inventory.totals('sku-cap').sold], [1, 1, 2]);
  });

  it('bug_recovery_takes_a_busy_order_store_for_no_order', () => {
    const env = mk({ shipDelayMs: 5 * MINUTE, crashAfterStep: dieAfter('create_order') });
    const st = start(env, 'u', 'key-00001', [['sku-cap', 2]]);
    pay(env, st);
    env.later(31_000);
    busy(env.shop.stores.orders, 'order:');
    background(env, 10 * MINUTE);
    assert.equal(state(env, st), 'done');
    const f = env.shop.fulfilment.stats;
    assert.deepEqual([f.shipped, f.captured], [1, 1]);
  });

  it('bug_partial_stock_commit_leaves_units_committed_without_an_order', () => {
    const env = mk();
    const st = start(env, 'u', 'key-00001', [['sku-cap', 2], ['sku-mug', 1]]);
    busy(env.shop.stores.inventory, 'stock:sku-mug');
    assert.equal(pay(env, st).error, 'BUSY');
    for (const sku of ['sku-cap', 'sku-mug']) assertNothingLeft(env, sku);
  });

  it('bug_undo_of_a_partial_reservation_is_dropped', () => {
    const env = mk({ stock: [['sku-cap', 'w-east', 5, 1], ['sku-mug', 'w-east', 5, 1]] });
    // The mug's hold is refused, then giving the caps back finds their partition busy.
    busy(env.shop.stores.inventory, 'stock:sku-mug');
    busy(env.shop.stores.inventory, 'stock:sku-cap', { skip: 1 });
    assert.equal(start(env, 'u', 'key-00001', [['sku-cap', 2], ['sku-mug', 1]]).error, 'BUSY');
    assertNothingLeft(env, 'sku-cap');
  });

  it('bug_my_orders_loses_an_order_when_the_index_is_busy', () => {
    const env = mk();
    const st = start(env, 'u', 'key-00001', [['sku-cap', 1]]);
    busy(env.shop.stores.index, 'uorders:');
    pay(env, st);
    env.later(5000);
    assert.deepEqual(env.s((cb) => env.shop.orders.myOrders('u', null, cb)).orders, [st.orderId]);
  });
});

describe('regression: payment gateway', () => {
  it('bug_unanswered_fence_lets_two_processors_authorize', () => {
    const clock = new SimClock();
    let first = true;
    // The first request takes 5 s; the status says "not found" in time, but the voids fail for 10 s.
    const A = new PaymentProvider({
      name: 'A', clock, latencyMs: () => 150,
      faults: (now, op) => {
        if (op === 'authorize' && first) {
          first = false;
          return { mode: 'slow', extraMs: 4900 };
        }
        return { mode: op === 'void' && now < 10_000 ? 'error' : 'ok' };
      },
    });
    const g = new PaymentGateway({ providers: [A, new PaymentProvider({ name: 'B', clock })], clock });
    let code = 'authorized';
    g.authorize({ key: 'chk-1:auth', amountCents: 5000 }, (err) => {
      if (err) code = err.code;
    });
    clock.run(MINUTE);
    assert.equal(code, 'PAYMENT_UNKNOWN', 'no fence, no second processor');
    assert.equal(g.openHolds().count, 0, 'and the void got through in the end');
  });

  it('bug_late_answer_closes_an_open_breaker', () => {
    const clock = new SimClock();
    const b = new CircuitBreaker({ clock, openMs: 10_000 });
    const before = b.begin(); // still waiting when the others fail
    for (let i = 0; i < 10; i++) b.record(b.begin(), false);
    assert.equal(b.state, 'open');
    clock.run(100);
    b.record(before, true);
    assert.equal(b.state, 'open', 'an old success says nothing about now');
    clock.run(5000);
    b.record(before, false);
    clock.run(10_000);
    assert.equal(b.state, 'half-open', 'and an old failure does not restart the 10 s');
    const probe = b.begin();
    assert.equal(b.allow(), false, 'one probe at a time');
    b.record(before, true);
    assert.equal(b.state, 'half-open');
    b.record(probe, false);
    assert.equal(b.state, 'open');
    clock.run(20_000);
    b.record(b.begin(), true);
    assert.equal(b.state, 'closed');
  });
});

describe('regression: limits and carts', () => {
  it('bug_purchase_limit_capped_only_the_cart_line', () => {
    const env = mk({ reservationTtlMs: MINUTE });
    const flash = [['sku-flash', 1]];
    const a = start(env, 'u', 'key-00001', flash);
    assert.equal(again(env, 'u', 'key-00002').error, 'PURCHASE_LIMIT', 'one unit held, whatever the key');
    assert.equal(env.shop.inventory.totals('sku-flash').held, 1);
    assert.equal(env.s((cb) => env.shop.checkout.cancel('u', a.checkoutId, cb)).cancelled, true);
    const b = again(env, 'u', 'key-00003');
    assert.equal(b.state, 'reserved', 'cancelling gives the limit back');
    env.later(2 * MINUTE);
    env.shop.inventory.sweep();
    const c = again(env, 'u', 'key-00004');
    assert.equal(c.state, 'reserved', 'and so does the TTL');
    assert.equal(env.t((cb) => env.shop.checkout.pay({ checkoutId: c.checkoutId, userId: 'u', card: 'declined' }, cb)).error, 'DECLINED');
    const d = again(env, 'u', 'key-00005');
    assert.equal(pay(env, d).state, 'confirmed', 'and so does a declined card');
    env.later(60 * MINUTE);
    assert.equal(start(env, 'u', 'key-00006', flash).error, 'PURCHASE_LIMIT', 'a bought unit counts for good');
    assert.equal(start(env, 'v', 'key-00001', flash).state, 'reserved', 'another customer is not affected');
  });

  it('a hold that expired during the payment cannot pass the limit either', () => {
    let calls = 0; // the first authorization is slow
    const env = mk({ reservationTtlMs: 1000 }, { payMs: () => (calls++ === 0 ? 1500 : 100) });
    const a = start(env, 'u', 'key-00001', [['sku-flash', 1]]);
    env.later(900);
    let first;
    env.shop.checkout.pay({ checkoutId: a.checkoutId, userId: 'u' }, (err, r) => {
      first = err?.code ?? r.state;
    });
    env.later(200);
    const b = again(env, 'u', 'key-00002'); // the first hold is over
    assert.equal(pay(env, b).state, 'confirmed');
    env.later(5000);
    assert.equal(first, 'PURCHASE_LIMIT');
    assert.deepEqual([env.shop.orders.stats.created, env.shop.payments.openHolds().count, env.shop.inventory.totals('sku-flash').sold], [1, 1, 1]);
  });

  it('bug_second_guest_cart_is_deleted_as_a_replay', () => {
    const { shop, s } = mk();
    const visit = (sku) => {
      s((cb) => shop.carts.add({ guestId: 'g' }, sku, 1, cb));
      return s((cb) => shop.carts.merge('g', 'u', cb));
    };
    assert.equal(visit('sku-tee').merged, true);
    assert.equal(visit('sku-lamp').merged, true, 'the same browser, another cart');
    assert.deepEqual(s((cb) => shop.carts.get({ userId: 'u' }, cb)).lines.map((l) => l.sku), ['sku-tee', 'sku-lamp']);
  });

  it('bug_item_added_during_a_merge_is_lost', () => {
    const { shop, s, all } = mk();
    s((cb) => shop.carts.add({ guestId: 'g' }, 'sku-tee', 1, cb));
    // The other tab adds a lamp after the merge read the guest cart and before it removes it.
    all([(cb) => shop.carts.merge('g', 'u', cb), (cb) => shop.clock.after(0.5, () => shop.carts.add({ guestId: 'g' }, 'sku-lamp', 1, cb))]);
    assert.deepEqual(s((cb) => shop.carts.get({ guestId: 'g' }, cb)).lines.map((l) => [l.sku, l.qty]), [['sku-lamp', 1]]);
    assert.equal(s((cb) => shop.carts.merge('g', 'u', cb)).merged, true);
    assert.deepEqual(s((cb) => shop.carts.get({ userId: 'u' }, cb)).lines.map((l) => [l.sku, l.qty]), [['sku-tee', 1], ['sku-lamp', 1]]);
  });

  it('bug_item_added_after_an_interrupted_merge_is_lost', () => {
    const { shop, s, t } = mk();
    s((cb) => shop.carts.add({ guestId: 'g' }, 'sku-tee', 1, cb));
    busy(shop.stores.carts, 'cart:g:g', { skip: 1 }); // the user cart has the tee, but the guest cart is not removed
    assert.equal(t((cb) => shop.carts.merge('g', 'u', cb)).error, 'BUSY');
    s((cb) => shop.carts.add({ guestId: 'g' }, 'sku-tee', 1, cb));
    s((cb) => shop.carts.add({ guestId: 'g' }, 'sku-lamp', 1, cb));
    assert.equal(s((cb) => shop.carts.merge('g', 'u', cb)).merged, true, 'the login sent again brings what came later');
    assert.deepEqual(s((cb) => shop.carts.get({ userId: 'u' }, cb)).lines.map((l) => [l.sku, l.qty]), [['sku-tee', 2], ['sku-lamp', 1]]);
    assert.equal(s((cb) => shop.carts.get({ guestId: 'g' }, cb)).lines.length, 0);
  });

  it('bug_every_abandonment_of_a_cart_has_the_same_event_id', () => {
    const env = mk({ abandonAfterMs: MINUTE });
    const ids = [];
    env.shop.bus.subscribe('CartAbandoned', 'reminder-mail', (e) => ids.push(e.eventId));
    for (const owner of [{ userId: 'u' }, { userId: 'u' }, { guestId: 'g' }]) {
      env.s((cb) => env.shop.carts.add(owner, 'sku-cap', 1, cb));
      env.later(MINUTE + 1);
      env.shop.carts.sweepAbandoned();
      env.later(100);
    }
    assert.equal(ids.length, 3);
    assert.equal(new Set(ids).size, 3, 'a consumer with an inbox must see every one');
  });
});
