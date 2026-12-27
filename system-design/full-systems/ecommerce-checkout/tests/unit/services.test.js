/**
 * Unit tests of the building blocks: store, hash ring, inventory, cart,
 * promotions, tax, payments, waiting room, degradation, capacity. All on
 * virtual clocks: deterministic and fast.
 *
 * Author: Animesh Kumar Dubey
 */

import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { mk } from '../../scripts/scenarios.js';
import { capacityPlan, plan } from '../../src/capacity.js';
import { mulberry32, SimClock } from '../../src/clock.js';
import { Degrader, SlotPool } from '../../src/degrade.js';
import { HashRing, keyMovement, moduloRoute } from '../../src/hash.js';
import { Inventory } from '../../src/inventory.js';
import { PaymentGateway, PaymentProvider } from '../../src/payments.js';
import { bestCombination, candidates, evaluate, greedyCombination } from '../../src/promotions.js';
import { PartitionedStore, settle } from '../../src/store.js';
import { allocate, computeTax } from '../../src/tax.js';
import { WaitingRoom } from '../../src/waitingroom.js';

describe('partitioned store', () => {
  it('update is atomic and versioned; get returns a copy', () => {
    const clock = new SimClock();
    const st = new PartitionedStore({ clock, partitions: 4, netMs: 1, serviceMs: 0.1 });
    settle(clock, (cb) => st.put('k', { n: 1, list: [1] }, cb));
    const got = settle(clock, (cb) => st.get('k', cb));
    got.value.list.push(2);
    assert.deepEqual(st.peek('k'), { n: 1, list: [1] });
    let out;
    st.update('k', (cur) => ({ set: { ...cur.value, n: cur.value.n + 1 }, result: 'a' }), () => {});
    st.update('k', (cur) => ({ set: { ...cur.value, n: cur.value.n + 1 }, result: 'b' }), (e, r) => { out = r; });
    clock.run();
    assert.equal(out, 'b');
    assert.equal(st.peek('k').n, 3);
    assert.equal(st.raw('k').version, 3);
  });

  it('a partition sheds operations once its queue is longer than maxQueueMs', () => {
    const clock = new SimClock();
    const st = new PartitionedStore({ clock, partitions: 1, serviceMs: 1, maxQueueMs: 5 });
    const results = [];
    for (let i = 0; i < 20; i++) st.update('hot', () => ({ result: 'ok' }), (e) => results.push(e ? e.code : 'ok'));
    clock.run();
    assert.equal(results.filter((r) => r === 'ok').length, 6);
    assert.equal(results.filter((r) => r === 'BUSY').length, 14);
  });

  it('adding a partition moves about 1/N of the keys on a ring, most of them with modulo', () => {
    const keys = Array.from({ length: 20_000 }, (_, i) => `cart:u:${i}`);
    const a = new HashRing(64);
    const b = new HashRing(64);
    for (let i = 0; i < 8; i++) a.add(`p${i}`);
    for (let i = 0; i < 9; i++) b.add(`p${i}`);
    const ring = keyMovement(keys, (k) => a.route(k), (k) => b.route(k));
    const mod = keyMovement(keys, (k) => moduloRoute(k, 8), (k) => moduloRoute(k, 9));
    assert.ok(ring.movedPct > 7 && ring.movedPct < 16, `ring moved ${ring.movedPct}%`);
    assert.ok(mod.movedPct > 80, `modulo moved ${mod.movedPct}%`);
  });

  it('rebalancing copies moved keys (none lost) or loses them without the copy', () => {
    for (const copy of [true, false]) {
      const st = new PartitionedStore({ clock: new SimClock(), partitions: 4 });
      for (let i = 0; i < 1000; i++) st.seed(`k${i}`, i);
      const r = st.addPartitions(1, { copy });
      const found = Array.from({ length: 1000 }, (_, i) => st.raw(`k${i}`)).filter(Boolean).length;
      assert.equal(found, copy ? 1000 : 1000 - r.moved);
    }
  });
});

describe('inventory', () => {
  const inv = (o = {}) => {
    const clock = new SimClock();
    const store = new PartitionedStore({ clock, partitions: 16 });
    const i = new Inventory({ store, clock, ttlMs: 1000, ...o });
    return { clock, i };
  };

  it('holds are all or nothing and expire after the TTL', () => {
    const { clock, i } = inv();
    i.stock('sku-a', 'w-east', 5);
    i.stock('sku-b', 'w-east', 1);
    const ship = (a, b) => [{ wh: 'w-east', lines: [{ sku: 'sku-a', qty: a }, { sku: 'sku-b', qty: b }] }];
    assert.equal(settle(clock, (cb) => i.reserve('r1', ship(2, 1), cb)).ok, true);
    const r2 = settle(clock, (cb) => i.reserve('r2', ship(2, 1), cb));
    assert.deepEqual([r2.ok, r2.sku], [false, 'sku-b']);
    assert.equal(i.totals('sku-a').available, 3, 'r2 gave back its sku-a hold');
    clock.run(clock.now() + 1500);
    i.sweep();
    assert.equal(i.totals('sku-a').available, 5);
    assert.equal(i.stats.expired, 2);
  });

  it('commit is idempotent; a late commit takes the units again if they are still there', () => {
    const { clock, i } = inv();
    i.stock('sku-a', 'w-east', 3);
    const r = settle(clock, (cb) => i.reserve('r1', [{ wh: 'w-east', lines: [{ sku: 'sku-a', qty: 2 }] }], cb));
    assert.equal(settle(clock, (cb) => i.commit('r1', r.holds, cb)).ok, true);
    assert.equal(settle(clock, (cb) => i.commit('r1', r.holds, cb)).ok, true);
    assert.equal(i.totals('sku-a').sold, 2);
    const r2 = settle(clock, (cb) => i.reserve('r2', [{ wh: 'w-east', lines: [{ sku: 'sku-a', qty: 1 }] }], cb));
    clock.run(clock.now() + 2000);
    const c = settle(clock, (cb) => i.commit('r2', r2.holds, cb));
    assert.deepEqual([c.ok, c.late], [true, 1]);

    i.stock('sku-b', 'w-east', 1);
    const given = settle(clock, (cb) => i.reserve('r3', [{ wh: 'w-east', lines: [{ sku: 'sku-b', qty: 1 }] }], cb));
    settle(clock, (cb) => i.release('r3', given.holds, cb));
    assert.equal(settle(clock, (cb) => i.commit('r3', given.holds, cb)).ok, false, 'a hold that was given back cannot be committed any more');
  });

  it('plans one shipment from the nearest warehouse that has everything, else splits', () => {
    const { i } = inv();
    i.stock('sku-a', 'w-east', 2);
    i.stock('sku-a', 'w-central', 5);
    i.stock('sku-b', 'w-west', 5);
    assert.deepEqual(i.plan([{ sku: 'sku-a', qty: 2 }], 'NY').shipments.map((s) => s.wh), ['w-east']);
    const split = i.plan([{ sku: 'sku-a', qty: 4 }, { sku: 'sku-b', qty: 1 }], 'NY').shipments;
    assert.deepEqual(split.map((s) => [s.wh, s.lines]), [['w-east', [{ sku: 'sku-a', qty: 2 }]], ['w-central', [{ sku: 'sku-a', qty: 2 }]], ['w-west', [{ sku: 'sku-b', qty: 1 }]]]);
    assert.equal(i.plan([{ sku: 'sku-a', qty: 8 }], 'NY').error, 'OUT_OF_STOCK');
  });

  it('a bucketed SKU spreads its buckets over distinct partitions', () => {
    const { i } = inv();
    i.stock('sku-hot', 'w-central', 160, 16);
    const parts = new Set(i.buckets('sku-hot', 'w-central').map((k) => i.store.partitionOf(k).id));
    assert.equal(parts.size, 16);
    assert.equal(i.totals('sku-hot').available, 160);
  });
});

describe('cart', () => {
  it('caps a merged line at 10 per line and at the purchase limit; the guest cart is gone', () => {
    const { shop, s } = mk();
    s((cb) => shop.carts.add({ guestId: 'g' }, 'sku-socks', 6, cb));
    s((cb) => shop.carts.add({ guestId: 'g' }, 'sku-flash', 1, cb));
    s((cb) => shop.carts.add({ userId: 'u' }, 'sku-socks', 7, cb));
    s((cb) => shop.carts.add({ userId: 'u' }, 'sku-flash', 1, cb));
    const r = s((cb) => shop.carts.merge('g', 'u', cb));
    assert.deepEqual(r.conflicts.map((c) => [c.sku, c.result]), [['sku-socks', 10], ['sku-flash', 1]]);
    assert.equal(s((cb) => shop.carts.get({ guestId: 'g' }, cb)).lines.length, 0);
  });

  it('add and set take 1 to 10 of a product, never more', () => {
    const { shop, s } = mk();
    for (const qty of [0, 11, 1.5, '2']) assert.equal(s((cb) => shop.carts.add({ userId: 'u' }, 'sku-mug', qty, cb)).error, 'BAD_QTY', String(qty));
    s((cb) => shop.carts.add({ userId: 'u' }, 'sku-mug', 10, cb));
    assert.equal(s((cb) => shop.carts.setQty({ userId: 'u' }, 'sku-mug', 11, cb)).error, 'BAD_QTY');
    assert.equal(s((cb) => shop.carts.get({ userId: 'u' }, cb)).lines[0].qty, 10);
  });

  it('shows the shown price next to the current one', () => {
    const { shop, s } = mk();
    s((cb) => shop.carts.add({ userId: 'u' }, 'sku-mug', 2, cb));
    shop.catalog.setPrice('sku-mug', 1500);
    const v = s((cb) => shop.carts.get({ userId: 'u' }, cb));
    assert.deepEqual([v.shownSubtotalCents, v.currentSubtotalCents, v.priceChanged], [2500, 3000, true]);
  });

  it('clearing purchased lines is idempotent by checkout id and keeps what was added since', () => {
    const { shop, s } = mk();
    s((cb) => shop.carts.add({ userId: 'u' }, 'sku-mug', 2, cb));
    s((cb) => shop.carts.add({ userId: 'u' }, 'sku-cap', 1, cb));
    s((cb) => shop.carts.clearPurchased('u', 'c1', [{ sku: 'sku-mug', qty: 2 }], cb));
    s((cb) => shop.carts.clearPurchased('u', 'c1', [{ sku: 'sku-mug', qty: 2 }], cb));
    assert.deepEqual(s((cb) => shop.carts.get({ userId: 'u' }, cb)).lines.map((l) => [l.sku, l.qty]), [['sku-cap', 1]]);
  });
});

describe('promotions and tax', () => {
  const ctx = { lines: [{ sku: 'sku-socks', qty: 2, unitCents: 800 }, { sku: 'sku-lamp', qty: 1, unitCents: 6500 }, { sku: 'sku-tee', qty: 1, unitCents: 1999 }], shippingCents: 599 };

  it('stacking rules: one per group, exclusive alone, minimum subtotal, free shipping only on standard', () => {
    assert.equal(evaluate(['SAVE10', 'TAKE15'], ctx).valid, false);
    assert.equal(evaluate(['VIP20', 'FREESHIP'], ctx).valid, false);
    assert.match(evaluate(['VIP20'], ctx).reason, /subtotal/);
    assert.equal(evaluate(['FREESHIP'], { ...ctx, shippingOption: 'express' }).valid, false);
    const r = evaluate(['SOCKS-BOGO', 'SAVE10', 'FREESHIP'], ctx);
    assert.deepEqual([r.itemDiscountCents, r.orderDiscountCents, r.shippingDiscountCents], [800, 929, 599]);
  });

  it('the exhaustive search is never worse than greedy, and beats it here', () => {
    const codes = candidates(['SAVE10', 'TAKE15', 'FREESHIP']);
    const best = bestCombination(codes, ctx);
    const greedy = greedyCombination(codes, ctx);
    assert.ok(best.totalDiscountCents > greedy.totalDiscountCents);
    const rng = mulberry32(3);
    for (let i = 0; i < 200; i++) {
      const lines = [{ sku: 'sku-socks', qty: 1 + Math.floor(rng() * 4), unitCents: 800 }, { sku: 'sku-hoodie', qty: Math.floor(rng() * 5), unitCents: 4999 }].filter((l) => l.qty);
      const c = { lines, shippingCents: 599 };
      assert.ok(bestCombination(codes, c).totalDiscountCents >= greedyCombination(codes, c).totalDiscountCents);
    }
  });

  it('a name every object has ("constructor") is not a promotion code', () => {
    assert.deepEqual(candidates(['constructor', '__proto__', 'SAVE10']), ['SAVE10', 'SOCKS-BOGO']);
  });

  it('largest-remainder allocation always adds up to the total', () => {
    const rng = mulberry32(5);
    for (let i = 0; i < 500; i++) {
      const w = Array.from({ length: 1 + Math.floor(rng() * 6) }, () => Math.floor(rng() * 10_000));
      const total = Math.floor(rng() * 5000);
      const a = allocate(total, w);
      if (w.some((x) => x > 0)) assert.equal(a.reduce((t, x) => t + x, 0), total);
    }
  });

  it('taxes shipping where the region does (NY) and not where it does not (CA)', () => {
    const lines = [{ sku: 'sku-tee', cents: 1999 }];
    assert.ok(computeTax({ lines, orderDiscountCents: 0, shippingCents: 599, region: 'NY' }).shippingTaxCents > 0);
    assert.equal(computeTax({ lines, orderDiscountCents: 0, shippingCents: 599, region: 'CA' }).shippingTaxCents, 0);
    assert.equal(computeTax({ lines, orderDiscountCents: 0, shippingCents: 599, region: 'OR' }).taxCents, 0);
  });
});

describe('payments', () => {
  const setup = (faultsA = () => ({ mode: 'ok' }), o = {}) => {
    const clock = new SimClock();
    const A = new PaymentProvider({ name: 'A', clock, latencyMs: () => 100, faults: faultsA });
    const B = new PaymentProvider({ name: 'B', clock, latencyMs: () => 100 });
    return { clock, A, B, g: new PaymentGateway({ providers: [A, B], clock, timeoutMs: 1000, ...o }) };
  };

  it('authorize is idempotent by key at the processor', () => {
    const { clock, A } = setup();
    const a = settle(clock, (cb) => A.authorize({ key: 'k', amountCents: 100 }, cb));
    const b = settle(clock, (cb) => A.authorize({ key: 'k', amountCents: 100 }, cb));
    assert.equal(a.authId, b.authId);
    assert.equal(A.openHolds().count, 1);
  });

  it('a void by key before the authorization lands leaves a tombstone: the late request is refused', () => {
    const { clock, A } = setup();
    settle(clock, (cb) => A.void({ key: 'k' }, cb));
    assert.equal(settle(clock, (cb) => A.authorize({ key: 'k', amountCents: 100 }, cb)).status, 'voided');
    assert.equal(A.openHolds().count, 0);
  });

  it('captures per shipment add up to the authorization and are idempotent by capture key', () => {
    const { clock, g } = setup();
    const auth = settle(clock, (cb) => g.authorize({ key: 'chk', amountCents: 1000 }, cb));
    settle(clock, (cb) => g.capture(auth, 'cap:s1', 600, cb));
    settle(clock, (cb) => g.capture(auth, 'cap:s1', 600, cb));
    settle(clock, (cb) => g.capture(auth, 'cap:s2', 400, cb));
    assert.equal(g.openHolds().count, 0);
  });

  it('an authorization lapses after its TTL; capturing it then is refused and logged with the order id', () => {
    const { shop, s, t, later } = mk();
    const lines = [];
    shop.fulfilment.log = { info: () => {}, error: (msg, f) => lines.push([msg, f.orderId, f.reason]) };
    s((cb) => shop.carts.add({ userId: 'u' }, 'sku-mug', 1, cb));
    const st = t((cb) => shop.checkout.start({ userId: 'u', idempotencyKey: 'key-00001', address: { region: 'NY', zip: '10001' } }, cb));
    t((cb) => shop.checkout.pay({ checkoutId: st.checkoutId, userId: 'u' }, cb));
    later(8 * 24 * 3600_000);
    assert.equal(shop.providers.reduce((n, p) => n + p.expireAuths(), 0), 1);
    assert.equal(shop.payments.openHolds().count, 0);
    shop.fulfilment.shipAll();
    later(1000);
    assert.deepEqual(lines, [['capture refused', st.orderId, 'expired']]);
    assert.deepEqual([shop.fulfilment.stats.captured, shop.fulfilment.stats.captureRefused], [0, 1]);
  });

  it('a capture whose first answer was lost is counted once', () => {
    const { shop, s, t, later } = mk({ shipDelayMs: 1000 });
    s((cb) => shop.carts.add({ userId: 'u' }, 'sku-mug', 1, cb));
    const st = t((cb) => shop.checkout.start({ userId: 'u', idempotencyKey: 'key-00001', address: { region: 'NY', zip: '10001' } }, cb));
    t((cb) => shop.checkout.pay({ checkoutId: st.checkoutId, userId: 'u' }, cb));
    let captures = 0;
    shop.providers[0].faults = (now, op) => ({ mode: op === 'capture' && captures++ === 0 ? 'lost-response' : 'ok' });
    later(10_000);
    assert.equal(captures, 2);
    assert.deepEqual([shop.fulfilment.stats.captured, shop.fulfilment.stats.capturedCents], [1, st.totalCents]);
  });

  it('after a timeout the gateway asks for the status instead of authorizing again', () => {
    let first = true;
    const { clock, g, A, B } = setup((now, op) => (op === 'authorize' && first ? ((first = false), { mode: 'lost-response' }) : { mode: 'ok' }));
    const auth = settle(clock, (cb) => g.authorize({ key: 'chk', amountCents: 1000 }, cb));
    assert.equal(auth.provider, 'A');
    assert.equal(A.openHolds().count + B.openHolds().count, 1);
  });
});

describe('waiting room', () => {
  it('one place per device, early arrivals in random order, never admits more than the units', () => {
    const clock = new SimClock();
    const room = new WaitingRoom({ clock, rng: mulberry32(1), units: 5, admitPerSec: 100, lotteryMs: 1000 });
    const order = [];
    for (let i = 0; i < 20; i++) clock.after(i, () => room.join(`u${i}`, `d${i}`, (turn) => order.push([`u${i}`, turn])));
    clock.after(5, () => assert.equal(room.join('u-again', 'd3', () => {}).ok, false));
    clock.run(3000);
    const admitted = order.filter(([, t]) => t === 'admitted').map(([u]) => u);
    assert.equal(admitted.length, 5, 'only as many as the units while nobody has bought or failed');
    assert.notDeepEqual(admitted, ['u0', 'u1', 'u2', 'u3', 'u4'], 'arrival order inside the lottery window does not matter');
    for (let i = 0; i < 5; i++) room.bought();
    clock.run(4000);
    assert.equal(order.filter(([, t]) => t === 'sold_out').length, 15);
    room.stop();
  });
});

describe('degradation', () => {
  it('switches recommendations off above the high-water mark and back on after the hold', () => {
    const clock = new SimClock();
    const pool = new SlotPool(10, clock);
    const d = new Degrader({ clock, pool, highWater: 0.7, lowWater: 0.5, holdMs: 5000, intervalMs: 1000 });
    for (let i = 0; i < 9; i++) pool.acquire();
    clock.run(1000);
    assert.equal(d.check(), 1);
    assert.equal(d.allowRecommendations(), false);
    for (let i = 0; i < 9; i++) pool.release();
    clock.run(3000);
    assert.equal(d.check(), 1, 'held for holdMs after the last high reading');
    clock.run(8000);
    d.check();
    clock.run(9000);
    assert.equal(d.check(), 0);
  });
});

describe('capacity plan', () => {
  it('grows with the load and keeps the hot SKU within its per-bucket budget', () => {
    const [a, b, c] = capacityPlan().rows;
    assert.ok(a.storePartitions <= b.storePartitions && b.storePartitions <= c.storePartitions);
    assert.ok(a.checkoutInstances <= b.checkoutInstances && b.checkoutInstances <= c.checkoutInstances);
    for (const r of [a, b, c]) assert.ok(r.flashBucketsWithRoom < r.flashBucketsNoRoom);
    assert.equal(plan(1).paymentAccounts >= 2, true, 'always a second account or processor to fail over to');
  });
});
