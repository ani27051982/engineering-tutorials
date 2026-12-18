/**
 * The worked examples of the README. Each one runs the real services on a
 * virtual clock (deterministic) and returns plain data; generate-golden.js
 * writes it to tests/regression/golden/{name}.json and run-scenarios.js
 * prints it.
 *
 *   cart          guest and user carts, merge conflicts, retried login, lost updates, stale prices, abandonment
 *   pricing       promotions (stacking, best combination vs greedy), per-user limits, tax allocation
 *   checkout      what goes wrong without each piece of the saga, and split shipments
 *   payments      timeouts, status queries, fencing, fallback, breaker, captures per shipment
 *   partitioning  carts by user, orders by id, inventory by sku+warehouse(+bucket), rebalancing, read-your-writes
 *   flash_naive   the naive flash-sale design at a tenth of the size, next to buckets
 *   capacity      the 1x, 10x and 100x plan
 *
 * Author: Animesh Kumar Dubey
 */

import { capacityPlan } from '../src/capacity.js';
import { SimClock } from '../src/clock.js';
import { HashRing, keyMovement, moduloRoute } from '../src/hash.js';
import { PaymentGateway, PaymentProvider } from '../src/payments.js';
import { priceOrder } from '../src/pricing.js';
import { bestCombination, candidates, greedyCombination } from '../src/promotions.js';
import { createShop, DEFAULT_STOCK } from '../src/shop.js';
import { FLASH, FLASH_CONFIGS, FLASH_NAIVE, runFlash } from '../src/simulation.js';
import { parallel, PartitionedStore, settle } from '../src/store.js';
import { computeTax } from '../src/tax.js';

const NY = { region: 'NY', zip: '10001' };

/** A shop on a fresh virtual clock with small, fixed latencies. */
export function mk(options = {}, latency = {}) {
  const clock = new SimClock();
  const shop = createShop({ clock, options: { degrade: false, ...options }, latency: { netMs: 0.5, payMs: () => 150, pricingMs: () => 3, taxMs: () => 5, ...latency } });
  const s = (fn) => settle(clock, fn);
  /** Result or `{error: code}`. */
  const t = (fn) => {
    try {
      return s(fn);
    } catch (e) {
      if (!e.toJSON) return { error: e.code ?? e.message };
      const { message, ...details } = e.toJSON();
      void message;
      return { ...details, error: e.code };
    }
  };
  /** Runs operations concurrently; each result or `{error: code}`. */
  const all = (fns) => s((cb) => parallel(fns.map((fn) => (done) => fn((e, r) => done(null, e ? { error: e.code ?? e.message } : r))), cb));
  const later = (ms) => clock.run(clock.now() + ms);
  return { clock, shop, s, t, all, later };
}

/** A user's cart, then a checkout start and pay; returns both answers. */
function buy(env, userId, key, lines, extra = {}) {
  for (const [sku, qty] of lines) env.s((cb) => env.shop.carts.add({ userId }, sku, qty, cb));
  const start = env.t((cb) => env.shop.checkout.start({ userId, idempotencyKey: key, address: NY, ...extra }, cb));
  return start;
}

// ---------------------------------------------------------------------------

/** 1. Carts. */
export function cart() {
  const env = mk({}, {});
  const { shop, s, all } = env;
  s((cb) => shop.carts.add({ guestId: 'g1' }, 'sku-socks', 3, cb));
  s((cb) => shop.carts.add({ guestId: 'g1' }, 'sku-lamp', 1, cb));
  s((cb) => shop.carts.add({ guestId: 'g1' }, 'sku-flash', 1, cb));
  s((cb) => shop.carts.add({ userId: 'ann' }, 'sku-socks', 9, cb));
  s((cb) => shop.carts.add({ userId: 'ann' }, 'sku-flash', 1, cb));
  s((cb) => shop.carts.add({ userId: 'ann' }, 'sku-tee', 1, cb));
  const merge = s((cb) => shop.carts.merge('g1', 'ann', cb));
  const after = s((cb) => shop.carts.get({ userId: 'ann' }, cb));

  // The login request sent twice (a retry, two tabs): both read the guest
  // cart before either deletes it.
  const twice = (mergeMarker) => {
    const e = mk({ mergeMarker });
    e.s((cb) => e.shop.carts.add({ guestId: 'g2' }, 'sku-mug', 2, cb));
    e.s((cb) => e.shop.carts.add({ userId: 'bob' }, 'sku-mug', 1, cb));
    const rs = e.all([(cb) => e.shop.carts.merge('g2', 'bob', cb), (cb) => e.shop.carts.merge('g2', 'bob', cb)]);
    const c = e.s((cb) => e.shop.carts.get({ userId: 'bob' }, cb));
    return { mergeMarker, merges: rs.filter((r) => r.merged).length, replays: rs.filter((r) => r.replay).length, mugQty: c.lines.find((l) => l.sku === 'sku-mug').qty, expected: 3 };
  };

  // Two devices add different items at the same moment.
  const lost = (casWrites) => {
    const e = mk({ casWrites });
    e.all([(cb) => e.shop.carts.add({ userId: 'cy' }, 'sku-cap', 1, cb), (cb) => e.shop.carts.add({ userId: 'cy' }, 'sku-bottle', 1, cb)]);
    const c = e.s((cb) => e.shop.carts.get({ userId: 'cy' }, cb));
    return { casWrites, lines: c.lines.map((l) => l.sku), expectedLines: 2 };
  };

  // The tee goes from 19.99 to 24.99 while it sits in the cart.
  const stale = (revalidate) => {
    const e = mk({ revalidate });
    e.s((cb) => e.shop.carts.add({ userId: 'dee' }, 'sku-tee', 2, cb));
    e.shop.catalog.setPrice('sku-tee', 2499);
    const view = e.s((cb) => e.shop.carts.get({ userId: 'dee' }, cb));
    const first = e.t((cb) => e.shop.checkout.start({ userId: 'dee', idempotencyKey: 'k-stale-1', address: { region: 'OR', zip: '97201' } }, cb));
    let again = null;
    if (first.error) {
      // The client shows the new total and the shopper confirms it (a new attempt, a new key).
      again = e.t((cb) => e.shop.checkout.start({ userId: 'dee', idempotencyKey: 'k-stale-2', address: { region: 'OR', zip: '97201' }, acceptedTotalCents: first.totalCents }, cb));
    }
    const started = again ?? first;
    const paid = started.error ? started : e.t((cb) => e.shop.checkout.pay({ checkoutId: started.checkoutId, userId: 'dee' }, cb));
    return {
      revalidate, cartShownCents: view.shownSubtotalCents, cartCurrentCents: view.currentSubtotalCents, firstAnswer: first.error ?? 'reserved', quotedCents: first.totalCents,
      chargedCents: paid.totalCents ?? null, staleCents: e.shop.checkout.stats.staleCents,
    };
  };

  // Abandonment: a cart left alone for abandonAfterMs emits one event.
  const ab = mk({ abandonAfterMs: 30 * 60_000 });
  ab.s((cb) => ab.shop.carts.add({ userId: 'eve' }, 'sku-hoodie', 1, cb));
  ab.s((cb) => ab.shop.carts.add({ userId: 'fay' }, 'sku-cap', 1, cb));
  ab.later(20 * 60_000);
  ab.s((cb) => ab.shop.carts.add({ userId: 'fay' }, 'sku-mug', 1, cb)); // fay comes back
  ab.later(11 * 60_000);
  const firstSweep = ab.shop.carts.sweepAbandoned();
  ab.later(60_000);
  const secondSweep = ab.shop.carts.sweepAbandoned();
  ab.later(30 * 60_000);
  const laterSweep = ab.shop.carts.sweepAbandoned();

  return {
    merge: { conflicts: merge.conflicts, lines: after.lines.map((l) => ({ sku: l.sku, qty: l.qty })) },
    retriedLogin: [twice(false), twice(true)],
    concurrentAdds: [lost(false), lost(true)],
    stalePrice: [stale(false), stale(true)],
    abandonment: { afterMin: [31, 32, 62], events: [firstSweep, secondSweep, laterSweep], note: 'eve at 31 min, nobody at 32 min (one event per idle cart), fay at 62 min (her cart changed at 20 min)' },
  };
}

/** 2. Pricing: promotions, per-user limits and tax. */
export function pricing() {
  const lines = [
    { sku: 'sku-socks', qty: 2, unitCents: 800 },
    { sku: 'sku-lamp', qty: 1, unitCents: 6500 },
    { sku: 'sku-tee', qty: 1, unitCents: 1999 },
  ];
  const ctx = { lines, shippingCents: 599, shippingOption: 'standard' };
  const entered = ['SAVE10', 'TAKE15', 'FREESHIP'];
  const codes = candidates(entered);
  const best = bestCombination(codes, ctx);
  const greedy = greedyCombination(codes, ctx);
  const vipCtx = { lines: [{ sku: 'sku-sneaker', qty: 3, unitCents: 8900 }], shippingCents: 599, shippingOption: 'standard' };
  const vip = bestCombination(candidates(['VIP20', 'SAVE10', 'TAKE15', 'FREESHIP']), vipCtx);
  const order = priceOrder({ lines, region: 'NY', shipments: [{ wh: 'w-east', lines: lines.map((l) => ({ sku: l.sku, qty: l.qty })) }], shippingOption: 'standard', codes: entered });

  // Tax: 10% off spread over three lines; the floor allocation loses cents.
  const taxLines = [{ sku: 'sku-tee', cents: 1999 }, { sku: 'sku-cap', cents: 2200 }, { sku: 'sku-bottle', cents: 1800 }];
  const discount = Math.floor((5999 * 10) / 100);
  const exact = computeTax({ lines: taxLines, orderDiscountCents: discount, shippingCents: 599, region: 'NY' });
  const floor = computeTax({ lines: taxLines, orderDiscountCents: discount, shippingCents: 599, region: 'NY', floorAllocation: true });

  // WELCOME5 is once per user; two checkouts of the same user race for it.
  const limit = (promoAtomic) => {
    const e = mk({ promoAtomic });
    const starts = ['k-welcome-1', 'k-welcome-2'].map((k, i) => {
      e.s((cb) => e.shop.carts.add({ userId: 'gus' }, i ? 'sku-cap' : 'sku-mug', 1, cb));
      return e.t((cb) => e.shop.checkout.start({ userId: 'gus', idempotencyKey: k, address: NY, promoCodes: ['WELCOME5'] }, cb));
    });
    const pays = e.all(starts.map((st) => (cb) => e.shop.checkout.pay({ checkoutId: st.checkoutId, userId: 'gus' }, cb)));
    return { promoAtomic, quotedWithWelcome5: starts.filter((x) => x.promoCodes?.includes('WELCOME5')).length, ordersWithWelcome5: pays.filter((p) => p.promoCodes?.includes('WELCOME5')).length, refusedAtPay: pays.filter((p) => p.error === 'PROMO_LIMIT').length, uses: e.shop.promoLedger.uses('WELCOME5', 'gus') };
  };

  const pick = (r) => ({ codes: r.codes, totalDiscountCents: r.totalDiscountCents });
  return {
    cart: lines, entered, candidates: codes,
    best: { ...pick(best), considered: best.considered, valid: best.valid }, greedy: pick(greedy),
    exclusive: { entered: ['VIP20', 'SAVE10', 'TAKE15', 'FREESHIP'], chosen: pick(vip) },
    order: { subtotalCents: order.subtotalCents, itemDiscountCents: order.itemDiscountCents, orderDiscountCents: order.orderDiscountCents, shippingCents: order.shippingCents, taxCents: order.taxCents, totalCents: order.totalCents, lines: order.lines },
    taxAllocation: {
      orderDiscountCents: discount,
      exact: { allocated: exact.discountAllocatedCents, lines: exact.lines, taxCents: exact.taxCents },
      floor: { allocated: floor.discountAllocatedCents, lostCents: discount - floor.discountAllocatedCents, taxCents: floor.taxCents },
    },
    perUserLimit: [limit(false), limit(true)],
  };
}

/** 3. The saga, one missing piece at a time. */
export function checkout() {
  // (a) The pay request is retried after its response was lost, and a
  // double click sends two at once.
  const retried = (idempotency) => {
    const e = mk({ idempotency });
    e.s((cb) => e.shop.carts.add({ userId: 'hal' }, 'sku-hoodie', 1, cb));
    e.s((cb) => e.shop.carts.add({ userId: 'ida' }, 'sku-hoodie', 1, cb));
    const a = e.t((cb) => e.shop.checkout.start({ userId: 'hal', idempotencyKey: 'k-retry-0001', address: NY }, cb));
    e.t((cb) => e.shop.checkout.pay({ checkoutId: a.checkoutId, userId: 'hal' }, cb));
    const retry = e.t((cb) => e.shop.checkout.pay({ checkoutId: a.checkoutId, userId: 'hal' }, cb));
    const b = e.t((cb) => e.shop.checkout.start({ userId: 'ida', idempotencyKey: 'k-click-0001', address: NY }, cb));
    const clicks = e.all([0, 1].map(() => (cb) => e.shop.checkout.pay({ checkoutId: b.checkoutId, userId: 'ida' }, cb)));
    e.later(1000);
    const holds = e.shop.payments.openHolds();
    return {
      idempotency, ordersFor2Buyers: e.shop.orders.stats.created, retryAnswer: retry.error ?? (retry.replay ? 'replay of the first order' : 'a second order'),
      doubleClickAnswers: clicks.map((c) => c.error ?? (c.replay ? 'replay' : 'order')), authorizedCents: holds.cents, expectedCents: 2 * a.totalCents,
    };
  };

  // (b) Five shoppers, two lamps (check-then-decrement vs atomic holds).
  const lamps = (inventoryMode) => {
    const stock = [...DEFAULT_STOCK.filter(([sku]) => sku !== 'sku-lamp'), ['sku-lamp', 'w-east', 2, 1]];
    const e = mk({ inventoryMode, stock, compensate: inventoryMode !== 'naive' });
    const users = ['u1', 'u2', 'u3', 'u4', 'u5'];
    for (const u of users) e.s((cb) => e.shop.carts.add({ userId: u }, 'sku-lamp', 1, cb));
    const starts = e.all(users.map((u) => (cb) => e.shop.checkout.start({ userId: u, idempotencyKey: `k-lamp-${u}-1`, address: NY }, cb)));
    const ok = starts.map((st, i) => [st, users[i]]).filter(([st]) => !st.error);
    const pays = e.all(ok.map(([st, u]) => (cb) => e.shop.checkout.pay({ checkoutId: st.checkoutId, userId: u }, cb)));
    e.later(1000);
    const t = e.shop.inventory.totals('sku-lamp');
    return { inventoryMode, startsAccepted: ok.length, orders: pays.filter((p) => !p.error).length, sold: t.sold, stock: 2, oversold: t.oversold, counterSays: t.available };
  };

  // (c) Eight shoppers reach the payment page with 10 sneakers each (all 80 in stock) and leave.
  const leak = (ttlMs) => {
    const e = mk({ reservationTtlMs: ttlMs });
    for (const u of ['a1', 'a2', 'a3', 'a4', 'a5', 'a6', 'a7', 'a8']) {
      e.s((cb) => e.shop.carts.add({ userId: u }, 'sku-sneaker', 10, cb));
      e.t((cb) => e.shop.checkout.start({ userId: u, idempotencyKey: `k-leave-${u}1`, address: NY }, cb));
    }
    e.shop.startBackground(1000);
    e.later(20 * 60_000);
    e.shop.stopBackground();
    const t = e.shop.inventory.totals('sku-sneaker');
    const late = e.t((cb) => {
      e.s((c2) => e.shop.carts.add({ userId: 'b1' }, 'sku-sneaker', 10, c2));
      e.shop.checkout.start({ userId: 'b1', idempotencyKey: 'k-late-b1', address: NY }, cb);
    });
    return { ttlMin: Number.isFinite(ttlMs) ? ttlMs / 60_000 : null, after20MinAvailable: t.available, held: t.held, stock: 80, nextShopper: late.error ?? 'reserved' };
  };

  // (d) The orchestrator dies right after the authorization.
  const crash = (compensate) => {
    let crashed = false;
    const e = mk({ compensate, crashAfterStep: (step) => step === 'authorize' && !crashed && (crashed = true) });
    e.s((cb) => e.shop.carts.add({ userId: 'ivy' }, 'sku-cap', 2, cb));
    const st = e.t((cb) => e.shop.checkout.start({ userId: 'ivy', idempotencyKey: 'k-crash-001', address: NY }, cb));
    const pay = e.t((cb) => e.shop.checkout.pay({ checkoutId: st.checkoutId, userId: 'ivy' }, cb));
    e.later(31_000);
    e.s((cb) => e.shop.checkout.recover(cb));
    e.later(5_000);
    const status = e.s((cb) => e.shop.checkout.status('ivy', st.checkoutId, cb));
    const t = e.shop.inventory.totals('sku-cap');
    return { compensate, clientSaw: pay.error ?? 'order', sagaState: status.state, orders: e.shop.orders.stats.created, openAuths: e.shop.payments.openHolds().count, heldCaps: t.held, compensations: { ...e.shop.checkout.compensations } };
  };

  // (e) The order service dies between writing the order and publishing OrderCreated.
  const dual = (outbox) => {
    const e = mk({ outbox, crashAfterWriteRate: 1, shipDelayMs: 60_000 });
    e.s((cb) => e.shop.carts.add({ userId: 'jo' }, 'sku-mug', 1, cb));
    const st = e.t((cb) => e.shop.checkout.start({ userId: 'jo', idempotencyKey: 'k-dual-0001', address: NY }, cb));
    e.t((cb) => e.shop.checkout.pay({ checkoutId: st.checkoutId, userId: 'jo' }, cb));
    e.shop.options.crashAfterWriteRate = 0;
    e.later(31_000);
    e.s((cb) => e.shop.checkout.recover(cb));
    e.later(120_000);
    const a = e.shop.audit();
    return { outbox, orders: e.shop.orders.stats.created, eventsPublished: e.shop.bus.stats.published, shipped: e.shop.fulfilment.stats.shipped, captured: e.shop.fulfilment.stats.captured, lostEvents: a.lostEvents, openAuths: a.openAuths };
  };

  // (f) A split shipment: 6 lamps to New York, 3 in w-east and 5 in w-central.
  const split = (() => {
    const stock = [...DEFAULT_STOCK.filter(([sku]) => sku !== 'sku-lamp'), ['sku-lamp', 'w-east', 3, 1], ['sku-lamp', 'w-central', 5, 1]];
    const e = mk({ stock, shipDelayMs: 1000 });
    e.s((cb) => e.shop.carts.add({ userId: 'kim' }, 'sku-lamp', 6, cb));
    e.s((cb) => e.shop.carts.add({ userId: 'kim' }, 'sku-socks', 2, cb));
    const st = e.t((cb) => e.shop.checkout.start({ userId: 'kim', idempotencyKey: 'k-split-001', address: NY, shippingOption: 'express' }, cb));
    const paid = e.t((cb) => e.shop.checkout.pay({ checkoutId: st.checkoutId, userId: 'kim' }, cb));
    e.later(10_000);
    const p = e.shop.providers.find((x) => x.name === paid.provider);
    const auth = [...p.auths.values()].find((x) => x.status !== 'declined');
    return {
      totalCents: st.totalCents, shippingCents: st.shippingCents, etaDays: st.etaDays,
      shipments: st.shipments.map((x) => ({ wh: x.wh, lines: x.lines, amountCents: x.amountCents, etaDays: x.etaDays })),
      captures: [...p.captures.entries()].map(([k, v]) => ({ key: k.replace(/-[0-9a-z]+-/, '-{order}-'), cents: v })),
      capturedCents: auth.capturedCents, authorizedCents: auth.amountCents,
    };
  })();

  return {
    retriedSubmit: [retried(false), retried(true)],
    oversell: [lamps('naive'), lamps('holds')],
    abandonedReservations: [leak(Infinity), leak(15 * 60_000)],
    crashAfterAuthorize: [crash(false), crash(true)],
    orderEvent: [dual(false), dual(true)],
    splitShipment: split,
  };
}

/** 4. Payment processors: timeouts, status queries, fallback. */
export function payments() {
  /** A processor whose calls fail in the order given, then work. */
  const scripted = (modes) => {
    let i = 0;
    return (now, op) => (op === 'authorize' && i < modes.length ? { mode: modes[i++] } : { mode: 'ok' });
  };
  const run = (name, o, faultsA, { later = 0, statusDown = false } = {}) => {
    const clock = new SimClock();
    const A = new PaymentProvider({ name: 'A', clock, latencyMs: () => 150, faults: faultsA });
    const B = new PaymentProvider({ name: 'B', clock, latencyMs: () => 200 });
    if (statusDown) {
      const f = A.faults;
      A.faults = (now, op) => (op === 'status' ? { mode: 'lost-request' } : f(now, op));
    }
    const g = new PaymentGateway({ providers: [A, B], clock, timeoutMs: 2000, ...o });
    const t0 = clock.now();
    let out;
    try {
      out = settle(clock, (cb) => g.authorize({ key: 'chk-1:auth', amountCents: 5000 }, cb));
    } catch (e) {
      out = { error: e.code };
    }
    const ms = clock.now() - t0;
    if (later) clock.run(clock.now() + later);
    const h = g.openHolds();
    return {
      case: name, result: out.error ?? `authorized at ${out.provider}`, ms, openHolds: h.count, heldCents: h.cents,
      statusQueries: g.stats.statusQueries, fallbacks: g.stats.fallbacks, fenced: g.stats.fenced,
    };
  };
  const blind = { statusQuery: false, fallback: true, voidOnGiveUp: false, breaker: false };
  const safe = { statusQuery: true, fallback: true, voidOnGiveUp: true, breaker: true };
  const rows = [
    run('response lost at A, blind retry at B', blind, scripted(['lost-response'])),
    run('response lost at A, status query', safe, scripted(['lost-response'])),
    run('request lost at A, status query, fence, B', safe, scripted(['lost-request'])),
    run('A answers 503, fallback to B', safe, scripted(['error'])),
    run('response lost at A and its status endpoint down: void by key', safe, scripted(['lost-response']), { statusDown: true, later: 60_000 }),
    run('A times out, no fallback, no void: hold left behind', { statusQuery: false, fallback: false, voidOnGiveUp: false, breaker: false }, scripted(['lost-response', 'lost-response'])),
  ];

  // The breaker: 40 authorizations while A fails every call.
  const breaker = (on) => {
    const clock = new SimClock();
    const A = new PaymentProvider({ name: 'A', clock, latencyMs: () => 150, faults: () => ({ mode: 'error' }) });
    const B = new PaymentProvider({ name: 'B', clock, latencyMs: () => 200 });
    const g = new PaymentGateway({ providers: [A, B], clock, breaker: on });
    const times = [];
    for (let i = 0; i < 40; i++) {
      const t0 = clock.now();
      settle(clock, (cb) => g.authorize({ key: `chk-${i}:auth`, amountCents: 1000 }, cb));
      times.push(clock.now() - t0);
    }
    return { breaker: on, callsToA: A.stats.calls, lastTenAvgMs: Math.round(times.slice(-10).reduce((a, b) => a + b, 0) / 10) };
  };
  return { authorize: rows, breaker: [breaker(false), breaker(true)] };
}

/** 5. Partitioning, rebalancing and read-your-writes. */
export function partitioning() {
  const users = Array.from({ length: 100_000 }, (_, i) => `cart:u:user${i}`);
  const ring8 = new HashRing(64);
  const ring9 = new HashRing(64);
  for (let i = 0; i < 8; i++) ring8.add(`p${i}`);
  for (let i = 0; i < 9; i++) ring9.add(`p${i}`);
  const ring = keyMovement(users, (k) => ring8.route(k), (k) => ring9.route(k));
  const mod = keyMovement(users, (k) => moduloRoute(k, 8), (k) => moduloRoute(k, 9));

  const rebalance = (copy) => {
    const clock = new SimClock();
    const st = new PartitionedStore({ clock, name: 'carts', partitions: 8 });
    for (const k of users.slice(0, 20_000)) st.seed(k, { lines: [] });
    const r = st.addPartitions(1, { copy });
    const found = users.slice(0, 20_000).filter((k) => st.raw(k)).length;
    return { copy, movedPct: r.movedPct, foundPct: Math.round((10_000 * found) / 20_000) / 100 };
  };

  // Spread: 50,000 orders by order id, and a hot SKU on 1 key vs 16 buckets.
  const spread = (keys, partitions) => {
    const counts = new Map();
    const r = new HashRing(64);
    for (let i = 0; i < partitions; i++) r.add(`p${i}`);
    for (const k of keys) counts.set(r.route(k), (counts.get(r.route(k)) ?? 0) + 1);
    const v = [...counts.values()];
    const mean = keys.length / partitions;
    return { partitionsUsed: v.length, maxOverMean: Math.round((100 * Math.max(...v)) / mean) / 100 };
  };
  const orders = Array.from({ length: 50_000 }, (_, i) => `order:o-${i.toString(36)}`);
  const env = mk({}, {});
  const bucketKeys = env.shop.inventory.buckets('sku-flash', 'w-central');
  const bucketParts = new Set(bucketKeys.map((k) => env.shop.stores.inventory.partitionOf(k).id));

  // Read-your-writes: the "my orders" index trails the orders by 500 ms.
  const ryw = (() => {
    const e = mk({}, { relayDelayMs: 500 });
    e.s((cb) => e.shop.carts.add({ userId: 'lea' }, 'sku-mug', 1, cb));
    const st = e.t((cb) => e.shop.checkout.start({ userId: 'lea', idempotencyKey: 'k-ryw-0001', address: NY }, cb));
    const paid = e.t((cb) => e.shop.checkout.pay({ checkoutId: st.checkoutId, userId: 'lea' }, cb));
    const plain = e.s((cb) => e.shop.orders.myOrders('lea', null, cb));
    const withLast = e.s((cb) => e.shop.orders.myOrders('lea', paid.orderId, cb));
    e.later(1000);
    const later = e.s((cb) => e.shop.orders.myOrders('lea', null, cb));
    return {
      rightAfter: { sees: plain.orders.length, source: plain.source },
      rightAfterWithLastOrderId: { sees: withLast.orders.length, source: withLast.source },
      oneSecondLater: { sees: later.orders.length, source: later.source },
    };
  })();

  return {
    keys: { carts: 'cart:u:{userId}', orders: 'order:{orderId}', inventory: 'stock:{sku}:{warehouse}:b{bucket}', index: 'uorders:{userId}', sagas: 'chk:{userId}.{idempotencyKey}' },
    addNinthPartition: { carts: 100_000, ringMovedPct: ring.movedPct, moduloMovedPct: mod.movedPct },
    rebalance: [rebalance(false), rebalance(true)],
    ordersSpread: { orders: 50_000, partitions: 8, ...spread(orders, 8) },
    hotSku: { oneKey: { partitionsUsed: 1 }, buckets: { buckets: bucketKeys.length, partitionsUsed: bucketParts.size } },
    readYourWrites: ryw,
  };
}

/** 6. The naive flash-sale design, at a tenth of the size (1,000 units, 20,000 shoppers). */
export function flash_naive() {
  const w = { ...FLASH, units: 1_000, humans: 19_000, bots: 200 };
  const keep = (r) => ({
    config: r.config, shoppers: r.shoppers, unitsSold: r.unitsSold, oversold: r.oversold, orders: r.orders, sold99Sec: r.sold99Sec,
    checkoutP99Ms: r.checkoutP99Ms, botSharePct: r.botSharePct, compensations: r.compensations,
  });
  return { units: w.units, shoppers: w.humans + w.bots * w.accountsPerBot, rows: [keep(runFlash(FLASH_NAIVE, w)), keep(runFlash(FLASH_CONFIGS[1], w))] };
}

/** 7. Capacity. */
export function capacity() {
  return capacityPlan();
}

export const SCENARIOS = { cart, pricing, checkout, payments, partitioning, flash_naive, capacity };
