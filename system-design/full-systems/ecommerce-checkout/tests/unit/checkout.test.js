/**
 * The checkout saga on a virtual clock: the happy path, replays, every
 * error code, compensations, expiry, recovery, and the per-step metrics.
 *
 * Author: Animesh Kumar Dubey
 */

import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { mk } from '../../scripts/scenarios.js';
import { Registry } from '../../src/metrics.js';
import { attachShop, createMetrics } from '../../src/observability.js';
import { DEFAULT_STOCK } from '../../src/shop.js';

const NY = { region: 'NY', zip: '10001' };

function started(env, userId = 'u', key = 'key-00001', lines = [['sku-mug', 2]], extra = {}) {
  for (const [sku, qty] of lines) env.s((cb) => env.shop.carts.add({ userId }, sku, qty, cb));
  return env.t((cb) => env.shop.checkout.start({ userId, idempotencyKey: key, address: NY, ...extra }, cb));
}

describe('checkout saga', () => {
  it('start prices, taxes and holds; pay authorizes, commits, creates the order and clears the cart', () => {
    const env = mk();
    const st = started(env);
    assert.equal(st.state, 'reserved');
    assert.equal(st.totalCents, st.subtotalCents - st.discountCents + st.shippingCents + st.taxCents);
    assert.equal(env.shop.inventory.totals('sku-mug').held, 2);
    const paid = env.t((cb) => env.shop.checkout.pay({ checkoutId: st.checkoutId, userId: 'u' }, cb));
    assert.equal(paid.state, 'confirmed');
    assert.equal(paid.orderId, st.orderId, 'the order id is fixed at start');
    assert.equal(env.shop.inventory.totals('sku-mug').sold, 2);
    assert.equal(env.s((cb) => env.shop.carts.get({ userId: 'u' }, cb)).lines.length, 0);
    assert.deepEqual(env.s((cb) => env.shop.checkout.status('u', st.checkoutId, cb)).steps, ['load_cart', 'validate', 'price', 'reserve_stock', 'hold_promos', 'authorize', 'commit_stock', 'create_order', 'commit_promos', 'clear_cart']);
  });

  it('the same Idempotency-Key replays the start; a different body with it is refused (422)', () => {
    const env = mk();
    const st = started(env);
    const again = env.t((cb) => env.shop.checkout.start({ userId: 'u', idempotencyKey: 'key-00001', address: NY }, cb));
    assert.deepEqual([again.checkoutId, again.replay], [st.checkoutId, true]);
    const other = env.t((cb) => env.shop.checkout.start({ userId: 'u', idempotencyKey: 'key-00001', address: { region: 'CA', zip: '94105' } }, cb));
    assert.equal(other.error, 'IDEMPOTENCY_MISMATCH');
    assert.equal(env.shop.inventory.totals('sku-mug').held, 2, 'held once');
  });

  it('two pays at once: one runs, the other gets IN_PROGRESS; a later one replays', () => {
    const env = mk();
    const st = started(env);
    const [a, b] = env.all([0, 1].map(() => (cb) => env.shop.checkout.pay({ checkoutId: st.checkoutId, userId: 'u' }, cb)));
    assert.deepEqual([a.state, b.error], ['confirmed', 'IN_PROGRESS']);
    const c = env.t((cb) => env.shop.checkout.pay({ checkoutId: st.checkoutId, userId: 'u' }, cb));
    assert.deepEqual([c.orderId, c.replay], [a.orderId, true]);
    assert.equal(env.shop.orders.stats.created, 1);
  });

  it('error codes: empty cart, bad address, unknown checkout, another user, out of stock', () => {
    const env = mk();
    assert.equal(env.t((cb) => env.shop.checkout.start({ userId: 'u', idempotencyKey: 'key-empty1', address: NY }, cb)).error, 'EMPTY_CART');
    assert.equal(env.t((cb) => env.shop.checkout.start({ userId: 'u', idempotencyKey: 'key-bad001', address: { region: 'ZZ', zip: '1' } }, cb)).error, 'BAD_REQUEST');
    // Names that every JavaScript object has, and the wrong types: a 400, not an exception.
    for (const extra of [
      { address: { region: 'constructor', zip: '10001' } }, { address: { region: '__proto__', zip: '10001' } }, { address: { region: ['NY'], zip: '10001' } },
      { shippingOption: 'toString' }, { shippingOption: '' }, { promoCodes: '' }, { promoCodes: 0 }, { promoCodes: 'SAVE10' }, { acceptedTotalCents: '100' },
    ]) assert.equal(env.t((cb) => env.shop.checkout.start({ userId: 'u', idempotencyKey: 'key-bad002', address: NY, ...extra }, cb)).error, 'BAD_REQUEST', JSON.stringify(extra));
    assert.equal(env.t((cb) => env.shop.checkout.pay({ checkoutId: 'u.nope', userId: 'u' }, cb)).error, 'NOT_FOUND');
    const st = started(env);
    assert.equal(env.t((cb) => env.shop.checkout.pay({ checkoutId: st.checkoutId, userId: 'mallory' }, cb)).error, 'NOT_FOUND');
    const stock = [...DEFAULT_STOCK.filter(([sku]) => sku !== 'sku-lamp'), ['sku-lamp', 'w-east', 1, 1]];
    const e2 = mk({ stock });
    assert.equal(started(e2, 'v', 'key-lamp01', [['sku-lamp', 2]]).error, 'OUT_OF_STOCK');
  });

  it('a declined card compensates: holds released, promotion use given back, nothing charged', () => {
    const env = mk();
    const st = started(env, 'u', 'key-decl01', [['sku-mug', 1]], { promoCodes: ['WELCOME5'] });
    const r = env.t((cb) => env.shop.checkout.pay({ checkoutId: st.checkoutId, userId: 'u', card: 'declined' }, cb));
    assert.equal(r.error, 'DECLINED');
    assert.equal(env.shop.inventory.totals('sku-mug').held, 0);
    assert.equal(env.shop.promoLedger.uses('WELCOME5', 'u'), 0);
    assert.equal(env.shop.payments.openHolds().count, 0);
    assert.ok(env.shop.checkout.compensations.release_stock >= 1);
  });

  it('undoes the steps in reverse order when the stock is gone after the card was authorized', () => {
    let calls = 0; // the first authorization outlasts the hold
    const env = mk({ reservationTtlMs: 1000, stock: [['sku-lamp', 'w-east', 1, 1]] }, { payMs: () => (calls++ === 0 ? 1500 : 100) });
    const a = started(env, 'a', 'key-late01', [['sku-lamp', 1]], { promoCodes: ['WELCOME5'] });
    const undone = [];
    for (const [service, name] of [[env.shop.payments, 'void'], [env.shop.promoLedger, 'release'], [env.shop.inventory, 'release']]) {
      const real = service[name].bind(service);
      service[name] = (...args) => (undone.push(`${service.constructor.name}.${name}`), real(...args));
    }
    let first;
    env.later(900);
    env.shop.checkout.pay({ checkoutId: a.checkoutId, userId: 'a' }, (err) => { first = err.code; });
    env.later(200);
    env.shop.inventory.sweep();
    const b = started(env, 'b', 'key-late02', [['sku-lamp', 1]]);
    assert.equal(env.t((cb) => env.shop.checkout.pay({ checkoutId: b.checkoutId, userId: 'b' }, cb)).state, 'confirmed');
    env.later(5000);
    assert.equal(first, 'OUT_OF_STOCK');
    assert.deepEqual(undone, ['PaymentGateway.void', 'PromoLedger.release', 'Inventory.release']);
    assert.deepEqual([env.shop.inventory.totals('sku-lamp').sold, env.shop.payments.openHolds().count], [1, 1]);
  });

  it('a reservation past its TTL cannot be paid (410) and its stock is back', () => {
    const env = mk({ reservationTtlMs: 60_000 });
    const st = started(env);
    env.shop.startBackground(1000);
    env.later(61_000);
    env.shop.stopBackground();
    assert.equal(env.t((cb) => env.shop.checkout.pay({ checkoutId: st.checkoutId, userId: 'u' }, cb)).error, 'CHECKOUT_EXPIRED');
    assert.equal(env.shop.inventory.totals('sku-mug').held, 0);
    assert.equal(env.shop.checkout.stats.expiredSagas, 1);
  });

  it('cancel releases the holds once', () => {
    const env = mk();
    const st = started(env);
    assert.equal(env.s((cb) => env.shop.checkout.cancel('u', st.checkoutId, cb)).cancelled, true);
    assert.equal(env.s((cb) => env.shop.checkout.cancel('u', st.checkoutId, cb)).cancelled, false);
    assert.equal(env.shop.inventory.totals('sku-mug').held, 0);
  });

  it('a price change between cart and checkout answers PRICE_CHANGED with the new total; accepting it goes through', () => {
    const env = mk();
    env.s((cb) => env.shop.carts.add({ userId: 'u' }, 'sku-mug', 1, cb));
    env.shop.catalog.setPrice('sku-mug', 1500);
    const first = env.t((cb) => env.shop.checkout.start({ userId: 'u', idempotencyKey: 'key-price1', address: NY }, cb));
    assert.equal(first.error, 'PRICE_CHANGED');
    const ok = env.t((cb) => env.shop.checkout.start({ userId: 'u', idempotencyKey: 'key-price2', address: NY, acceptedTotalCents: first.totalCents }, cb));
    assert.equal(ok.totalCents, first.totalCents);
  });

  it('recovery after a crash after the pivot goes forward: the order stands and the cart is cleared', () => {
    let crashed = false;
    const env = mk({ crashAfterStep: (step) => step === 'create_order' && !crashed && (crashed = true) });
    const st = started(env);
    assert.equal(env.t((cb) => env.shop.checkout.pay({ checkoutId: st.checkoutId, userId: 'u' }, cb)).error, 'CRASHED');
    env.later(31_000);
    env.s((cb) => env.shop.checkout.recover(cb));
    env.later(1000);
    assert.equal(env.s((cb) => env.shop.checkout.status('u', st.checkoutId, cb)).state, 'done');
    assert.equal(env.shop.orders.stats.created, 1);
    assert.equal(env.s((cb) => env.shop.carts.get({ userId: 'u' }, cb)).lines.length, 0);
    assert.equal(env.shop.payments.openHolds().count, 1, 'authorized, waiting to be captured at shipping');
  });

  it('records a duration per step and the funnel, and /metrics shows them', () => {
    const env = mk();
    const st = started(env);
    env.t((cb) => env.shop.checkout.pay({ checkoutId: st.checkoutId, userId: 'u' }, cb));
    const reg = new Registry();
    const m = createMetrics(reg, env.shop);
    attachShop(reg, m, env.shop);
    const text = reg.render();
    for (const step of ['load_cart', 'reserve_stock', 'authorize', 'create_order', 'start', 'pay']) assert.match(text, new RegExp(`checkout_step_duration_seconds_count\\{step="${step}"\\} 1`));
    assert.match(text, /checkout_funnel_total\{stage="ordered"\} 1/);
    assert.match(text, /inventory_oversold_units 0/);
    assert.ok(env.shop.checkout.steps.summary({ step: 'authorize' }).p50 >= 0.15, 'the processor takes 150 ms');
  });
});
