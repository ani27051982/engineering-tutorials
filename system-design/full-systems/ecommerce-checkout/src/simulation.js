/**
 * The load test on a virtual clock: a modelled workload drives the real
 * shop (cart, inventory, promotions, payment gateway, saga, outbox,
 * fulfilment) on a SimClock, so a 10-minute day and a 200,000-shopper
 * flash sale run in seconds and give the same numbers on every machine.
 *
 * Normal day: shoppers arrive (Poisson), add items as guests or signed
 * in, log in (cart merge), abandon carts, start checkouts, abandon at the
 * payment step, double-click "Place order", retry on timeouts, see
 * prices change under them, and processor A has a brownout. Five designs,
 * each adding one piece to the one before.
 *
 * Flash sale: 10,000 units of one item, 190,000 people and 2,000 bots
 * running 5 accounts each. Designs: one counter with atomic holds, 16
 * buckets, 16 buckets behind a waiting room, and the same without a
 * reservation TTL (the naive check-then-decrement counter runs at a tenth
 * of the size, see FLASH_NAIVE).
 * @module simulation
 *
 * Author: Animesh Kumar Dubey
 */

import { PAY_STEPS, START_STEPS } from './checkout.js';
import { mulberry32, SimClock } from './clock.js';
import { hash32 } from './hash.js';
import { percentile } from './metrics.js';
import { createShop } from './shop.js';
import { WaitingRoom } from './waitingroom.js';

const r2 = (x) => Math.round(x * 100) / 100;
const pct = (a, b) => (b ? r2((100 * a) / b) : 0);
const expo = (rng, mean) => -mean * Math.log(1 - rng());
/** A per-shopper coin in [0, 1): the same for a shopper in every design. */
const coin = (who, what) => hash32(`${who}:${what}`) / 4294967296;

/** The normal-day workload. */
export const DAY = Object.freeze({
  seed: 11, durationSec: 600, tailSec: 300, shoppersPerSec: 25,
  signedInPct: 65, oldCartPct: 20, linesMin: 1, linesMax: 3, thinkMeanMs: 8000,
  abandonCartPct: 45, abandonPayPct: 12, payThinkMeanMs: 20_000, doubleClickPct: 3, declinedPct: 1,
  promoPct: { SAVE10: 25, FREESHIP: 15, WELCOME5: 10 }, expressPct: 15,
  priceChangeEverySec: 20, startTimeoutMs: 5000, payTimeoutMs: 8000,
  brownout: { fromSec: 200, toSec: 320, lostResponse: 0.2, lostRequest: 0.1, error: 0.1, slowMs: 1200 },
  latency: { netMs: 0.4, serviceMs: 0.05, payBaseMs: 150, payMeanExtraMs: 60, pricingMs: 3, taxBaseMs: 5, taxMeanExtraMs: 5, recsMs: 200 },
  slots: 56, ttlSec: 120, shipDelaySec: 60, abandonAfterSec: 120, dupRate: 0.01, crashAfterWriteRate: 0.002, paymentTimeoutMs: 2000,
});

const NAIVE = {
  idempotency: false, compensate: false, revalidate: false, inventoryMode: 'naive', outbox: false, inbox: false, promoAtomic: false,
  statusQuery: false, fallback: true, voidOnGiveUp: false, breaker: false, degrade: false,
};
const SAGA = {
  idempotency: true, compensate: true, revalidate: true, inventoryMode: 'holds', outbox: true, inbox: true, promoAtomic: true,
  statusQuery: true, fallback: false, voidOnGiveUp: true, breaker: true, degrade: false,
};

/** Normal-day designs, each adding one piece to the one before. */
export const DAY_CONFIGS = [
  { config: 'naive (no keys, check-then-decrement, blind retry)', options: NAIVE },
  { config: 'saga + outbox + keys, holds without TTL, processor A only', options: { ...SAGA, reservationTtlMs: Infinity } },
  { config: '+ reservation TTL', options: { ...SAGA } },
  { config: '+ graceful degradation (recommendations off)', options: { ...SAGA, degrade: true } },
  { config: '+ processor B fallback (status query, fence, breaker)', options: { ...SAGA, degrade: true, fallback: true } },
];

const SKU_WEIGHTS = [['sku-tee', 22], ['sku-socks', 18], ['sku-mug', 15], ['sku-cap', 13], ['sku-bottle', 13], ['sku-hoodie', 12], ['sku-lamp', 4], ['sku-sneaker', 3]];
const REGION_WEIGHTS = [['NY', 30], ['CA', 30], ['TX', 25], ['OR', 15]];

function pickWeighted(rng, table) {
  const total = table.reduce((t, [, w]) => t + w, 0);
  let u = rng() * total;
  for (const [v, w] of table) {
    u -= w;
    if (u < 0) return v;
  }
  return table[table.length - 1][0];
}

/**
 * Runs `fn` with stack capture off: the simulations create hundreds of
 * thousands of expected errors (sold out, declined) and never print a stack.
 */
function withoutStacks(fn) {
  const limit = Error.stackTraceLimit;
  Error.stackTraceLimit = 0;
  try {
    return fn();
  } finally {
    Error.stackTraceLimit = limit;
  }
}

/** Calls `start(cb)` with a client-side timeout; a late answer is dropped. */
function timed(clock, ms, start, cb) {
  let done = false;
  const t = clock.after(ms, () => {
    if (done) return;
    done = true;
    cb(Object.assign(new Error('client timeout'), { code: 'TIMEOUT' }));
  });
  start((err, r) => {
    if (done) return;
    done = true;
    clock.cancel(t);
    cb(err, r);
  });
}

function stepTable(shop) {
  return [...START_STEPS, ...PAY_STEPS, 'start', 'pay'].map((step) => {
    const s = shop.checkout.steps.summary({ step });
    return { step, count: s.count, p50Ms: r2(s.p50 * 1000), p95Ms: r2(s.p95 * 1000), p99Ms: r2(s.p99 * 1000) };
  });
}

/** Users with more than one order, and with more than one authorization that took money. */
function doubles(shop) {
  const perUser = new Map();
  for (const [k, rec] of shop.stores.orders.entries()) {
    if (!k.startsWith('order:') || rec.value.fenced) continue;
    perUser.set(rec.value.userId, (perUser.get(rec.value.userId) ?? 0) + 1);
  }
  let doubleOrders = 0;
  for (const n of perUser.values()) if (n > 1) doubleOrders += n - 1;
  const charged = new Map();
  for (const p of shop.providers) {
    for (const a of p.byId.values()) {
      if (a.amountCents - a.voidedCents <= 0 || a.status === 'expired') continue;
      const user = a.key.split('.')[0];
      charged.set(user, (charged.get(user) ?? 0) + 1);
    }
  }
  let doubleCharged = 0;
  for (const n of charged.values()) if (n > 1) doubleCharged++;
  return { doubleOrders, doubleCharged };
}

const populations = new Map();

/**
 * The shoppers of a day, drawn once from the seed (Poisson arrivals and
 * every choice each shopper will make), so every design sees exactly the
 * same people doing exactly the same things.
 * @param {typeof DAY} w
 */
export function dayPopulation(w) {
  const k = JSON.stringify(w);
  if (populations.has(k)) return populations.get(k);
  const rng = mulberry32(w.seed);
  const out = [];
  for (let t = expo(rng, 1000 / w.shoppersPerSec); t < w.durationSec * 1000; t += expo(rng, 1000 / w.shoppersPerSec)) {
    const nLines = w.linesMin + Math.floor(rng() * (w.linesMax - w.linesMin + 1));
    out.push({
      at: t, signedIn: rng() * 100 < w.signedInPct, oldCartSku: rng() * 100 < w.oldCartPct ? pickWeighted(rng, SKU_WEIGHTS) : null,
      lines: Array.from({ length: nLines }, () => ({ sku: pickWeighted(rng, SKU_WEIGHTS), qty: rng() < 0.2 ? 2 : 1, thinkMs: expo(rng, w.thinkMeanMs) })),
      region: pickWeighted(rng, REGION_WEIGHTS), codes: Object.entries(w.promoPct).filter(([, p]) => rng() * 100 < p).map(([c]) => c),
      shippingOption: rng() * 100 < w.expressPct ? 'express' : 'standard', declined: rng() * 100 < w.declinedPct,
      abandonCart: rng() * 100 < w.abandonCartPct, abandonPay: rng() * 100 < w.abandonPayPct, payThinkMs: expo(rng, w.payThinkMeanMs),
      doubleClick: rng() * 100 < w.doubleClickPct, doubleClickDelayMs: 300 + 500 * rng(),
    });
  }
  populations.set(k, out);
  return out;
}

/**
 * One normal day for one design.
 * @param {object} options shop options
 * @param {typeof DAY} [w]
 * @param {{steps?: boolean}} [o]
 */
export function runDay(options, w = DAY, opts = {}) {
  return withoutStacks(() => runDayInner(options, w, opts));
}

function runDayInner(options, w, { steps = false }) {
  const clock = new SimClock();
  const rng = mulberry32(w.seed + 7); // price changes only
  const shopRng = mulberry32(w.seed + 1);
  const L = w.latency;
  const b = w.brownout;
  const shop = createShop({
    clock, rng: shopRng, maxSamples: 200_000,
    options: {
      ...options, slots: w.slots, reservationTtlMs: options.reservationTtlMs ?? w.ttlSec * 1000, shipDelayMs: w.shipDelaySec * 1000,
      abandonAfterMs: w.abandonAfterSec * 1000, dupRate: w.dupRate, crashAfterWriteRate: w.crashAfterWriteRate, paymentTimeoutMs: w.paymentTimeoutMs,
      faults: b ? { A: [[b.fromSec * 1000, b.toSec * 1000, b]] } : {},
    },
    latency: {
      netMs: L.netMs, serviceMs: L.serviceMs, recsMs: L.recsMs,
      payMs: () => L.payBaseMs + expo(shopRng, L.payMeanExtraMs), pricingMs: () => L.pricingMs, taxMs: () => L.taxBaseMs + expo(shopRng, L.taxMeanExtraMs),
    },
  });
  shop.startBackground(1000);
  const st = { shoppers: 0, cartsAbandoned: 0, startRequests: 0, payRequests: 0, doubleClicks: 0, payAbandoned: 0, ordered: 0, shed: 0, clientTimeouts: 0, serverErrors: 0, outcomes: {} };
  const outcome = (o) => {
    st.outcomes[o] = (st.outcomes[o] ?? 0) + 1;
  };
  const isServerError = (code) => ['SHED', 'BUSY', 'CRASHED', 'PAYMENT_UNAVAILABLE', 'PAYMENT_UNKNOWN'].includes(code);
  const view = () => shop.recommendations(() => {});
  const end = w.durationSec * 1000;

  // Price changes during the day.
  const reprice = () => {
    const sku = pickWeighted(rng, SKU_WEIGHTS);
    const p = shop.catalog.get(sku);
    const factor = 1 + (rng() < 0.5 ? -1 : 1) * (0.05 + 0.1 * rng());
    shop.catalog.setPrice(sku, Math.max(100, Math.round((p.priceCents * factor) / 10) * 10 - 1));
    if (clock.now() + w.priceChangeEverySec * 1000 < end) clock.after(w.priceChangeEverySec * 1000, reprice);
  };
  clock.after(w.priceChangeEverySec * 1000, reprice);

  const shopper = (i, P) => {
    st.shoppers++;
    const userId = `u${i}`;
    const { signedIn, region, codes, shippingOption, declined, abandonCart, abandonPay, doubleClick } = P;
    const owner = signedIn ? { userId } : { guestId: `g${i}` };
    if (P.oldCartSku) {
      // A line added earlier on another device.
      const p = shop.catalog.get(P.oldCartSku);
      shop.stores.carts.seed(`cart:u:${userId}`, { lines: [{ sku: P.oldCartSku, qty: 1, shownCents: p.priceCents, priceVersion: p.priceVersion, addedAt: clock.now() }], mergedGuests: [], checkedOut: [], updatedAt: clock.now() });
    }
    const nLines = P.lines.length;
    let attempts = 0;
    view();
    const addLine = (k) => {
      if (k >= nLines) return afterCart();
      const line = P.lines[k];
      clock.after(line.thinkMs, () => {
        view();
        shop.carts.add(owner, line.sku, line.qty, () => addLine(k + 1));
      });
    };
    const afterCart = () => {
      view();
      if (abandonCart) {
        st.cartsAbandoned++;
        return outcome('abandoned_cart');
      }
      if (signedIn) return startCheckout(null);
      shop.carts.merge(owner.guestId, userId, () => startCheckout(null));
    };
    const startCheckout = (accepted) => {
      attempts++;
      const key = `${userId}-${attempts}`;
      sendStart(key, accepted, 0);
    };
    const sendStart = (key, accepted, tries) => {
      st.startRequests++;
      const req = { userId, idempotencyKey: key, address: { region, zip: '10001' }, shippingOption, promoCodes: codes, acceptedTotalCents: accepted ?? undefined };
      timed(clock, w.startTimeoutMs, (cb) => shop.withSlot((k) => shop.checkout.start(req, k), cb), (err, r) => {
        if (!err) {
          if (abandonPay) {
            st.payAbandoned++;
            return outcome('abandoned_at_payment');
          }
          return clock.after(P.payThinkMs, () => sendPay(r.checkoutId, 0, false));
        }
        if (err.code === 'SHED') st.shed++;
        if (err.code === 'TIMEOUT') st.clientTimeouts++;
        if (isServerError(err.code)) st.serverErrors++;
        if (err.code === 'PRICE_CHANGED' && attempts < 3) return startCheckout(err.details.totalCents);
        if (['SHED', 'BUSY', 'TIMEOUT', 'IN_PROGRESS', 'CRASHED'].includes(err.code) && tries < 3) {
          return clock.after(1000 * (tries + 1), () => sendStart(options.idempotency ? key : `${key}r${tries}`, accepted, tries + 1));
        }
        outcome(`start_${err.code}`);
      });
    };
    const sendPay = (checkoutId, tries, isDouble) => {
      st.payRequests++;
      if (!isDouble && tries === 0 && doubleClick) {
        st.doubleClicks++;
        clock.after(P.doubleClickDelayMs, () => sendPay(checkoutId, 0, true));
      }
      timed(clock, w.payTimeoutMs, (cb) => shop.withSlot((k) => shop.checkout.pay({ checkoutId, userId, card: declined ? 'declined' : 'ok' }, k), cb), (err) => {
        if (isDouble) return; // the second click's answer is not what the page shows
        if (!err) {
          st.ordered++;
          return outcome('ordered');
        }
        payFailed(checkoutId, tries, err);
      });
    };
    const payFailed = (checkoutId, tries, err) => {
      if (err.code === 'SHED') st.shed++;
      if (err.code === 'TIMEOUT') st.clientTimeouts++;
      if (isServerError(err.code)) st.serverErrors++;
      if (err.code === 'IN_PROGRESS') return poll(checkoutId, tries, 0);
      if (['SHED', 'BUSY', 'TIMEOUT', 'CRASHED'].includes(err.code) && tries < 3) return clock.after(1000 * (tries + 1), () => sendPay(checkoutId, tries + 1, true));
      if ((err.code === 'PAYMENT_UNAVAILABLE' || err.code === 'PAYMENT_UNKNOWN') && attempts < 3) return clock.after(10_000, () => startCheckout(null));
      outcome(`pay_${err.code}`);
    };
    const poll = (checkoutId, tries, n) => {
      clock.after(1000, () => shop.checkout.status(userId, checkoutId, (err, s) => {
        if (err || s.state === 'paying') return n < 30 ? poll(checkoutId, tries, n + 1) : outcome('pay_gave_up');
        if (s.state === 'done') {
          st.ordered++;
          return outcome('ordered');
        }
        payFailed(checkoutId, tries + 1, { code: s.error?.error ?? 'FAILED' });
      }));
    };
    addLine(0);
  };

  // The same shoppers, arriving at the same times, for every design.
  dayPopulation(w).forEach((P, i) => clock.after(P.at, () => shopper(i, P)));
  clock.run(end + w.tailSec * 1000);
  shop.stopBackground();
  shop.inventory.sweep();
  clock.run(end + w.tailSec * 1000 + 60_000);

  const audit = shop.audit();
  const d = doubles(shop);
  const pay = shop.checkout.steps.summary({ step: 'pay' });
  const start = shop.checkout.steps.summary({ step: 'start' });
  const comp = shop.checkout.compensations;
  const row = {
    config: null, shoppers: st.shoppers, checkoutsStarted: shop.checkout.funnel.started, orders: shop.orders.stats.created,
    conversionPct: pct(shop.orders.stats.created, st.shoppers), doubleOrders: d.doubleOrders, doubleCharged: d.doubleCharged,
    oversold: audit.oversold, leakedUnits: audit.heldUnits, openAuths: audit.openAuths, lostEvents: audit.lostEvents, shippedTwice: audit.shippedTwice,
    staleOrders: shop.checkout.stats.staleOrders, serverErrorPct: pct(st.serverErrors, st.startRequests + st.payRequests), shed: st.shed,
    recsServedPct: pct(shop.degrader.stats.recsServed, shop.degrader.stats.recsServed + shop.degrader.stats.recsShed + shop.degrader.stats.recsDegraded),
    reservationExpiries: shop.checkout.stats.expiredSagas, expiredHolds: shop.inventory.stats.expired, compensations: comp.void_auth + comp.uncommit_stock + comp.release_stock + comp.release_promo,
    voids: shop.payments.stats.voids, fallbacks: shop.payments.stats.fallbacks, statusQueries: shop.payments.stats.statusQueries,
    degradedSec: r2(shop.degrader.stats.degradedMs / 1000), startP99Ms: r2(start.p99 * 1000), payP50Ms: r2(pay.p50 * 1000), payP95Ms: r2(pay.p95 * 1000), payP99Ms: r2(pay.p99 * 1000),
    funnel: { ...shop.checkout.funnel, cartsAbandoned: st.cartsAbandoned, abandonedCartEvents: shop.carts.stats.abandoned, payAbandoned: st.payAbandoned },
  };
  const detail = { outcomes: st.outcomes, results: shop.checkout.results, degradedSec: r2(shop.degrader.stats.degradedMs / 1000), poolPeakRejected: shop.pool.rejected, breakerTrips: [...shop.payments.breakers.values()].map((x) => x?.trips ?? 0) };
  return steps ? { row, steps: stepTable(shop), detail } : { row, detail };
}

/** The flash-sale workload. */
export const FLASH = Object.freeze({
  seed: 21, units: 10_000, humans: 190_000, bots: 2_000, accountsPerBot: 5, humanArrivalMeanMs: 6000, botWindowMs: 200,
  ttlSec: 60, abandonPct: 8, payThinkBaseMs: 6000, payThinkMeanMs: 6000, botPayMs: 300, declinedPct: 1.5, refreshPct: 30,
  refreshMinMs: 20_000, refreshMaxMs: 60_000, startTimeoutMs: 3000, payTimeoutMs: 8000, durationSec: 400,
  pageCacheMs: 1000, humanRetries: 2, botRetries: 5,
  inventory: { partitions: 16, serviceMs: 0.25, netMs: 0.3, maxQueueMs: 400 },
  payBaseMs: 150, payMeanExtraMs: 50, room: { admitPerSec: 2000, lotteryMs: 10_000 },
});

/**
 * The naive design (check at start, read-then-write at payment) at full
 * size sells tens of thousands of units it does not have; simulating every
 * one of those orders takes minutes, so it runs at a tenth of the size in
 * the worked examples (scripts/scenarios.js) instead of in this table.
 */
export const FLASH_NAIVE = { config: '1 counter, check at start, read-then-write at pay', buckets: 1, room: false, options: { inventoryMode: 'naive' } };

/** Flash-sale designs. */
export const FLASH_CONFIGS = [
  { config: '1 counter, atomic holds', buckets: 1, room: false, options: {} },
  { config: '16 buckets, atomic holds', buckets: 16, room: false, options: {} },
  { config: '16 buckets + waiting room', buckets: 16, room: true, options: {} },
  { config: '16 buckets + waiting room, holds without TTL', buckets: 16, room: true, options: { reservationTtlMs: Infinity } },
];

/**
 * One flash sale for one design.
 * @param {typeof FLASH_CONFIGS[number]} cfg
 * @param {typeof FLASH} [w]
 */
export function runFlash(cfg, w = FLASH) {
  return withoutStacks(() => runFlashInner(cfg, w));
}

function runFlashInner(cfg, w) {
  const clock = new SimClock();
  const rng = mulberry32(w.seed);
  const shopRng = mulberry32(w.seed + 1);
  const shop = createShop({
    clock, rng: shopRng, maxSamples: 600_000,
    options: {
      fallback: false, degrade: false, slots: 1e9, reservationTtlMs: w.ttlSec * 1000, ...cfg.options,
      stock: [['sku-flash', 'w-central', w.units, cfg.buckets]],
    },
    latency: {
      netMs: w.inventory.netMs, serviceMs: 0.02, inventoryServiceMs: w.inventory.serviceMs, maxQueueMs: w.inventory.maxQueueMs,
      payMs: () => w.payBaseMs + expo(shopRng, w.payMeanExtraMs), pricingMs: () => 2, taxMs: () => 3,
    },
  });
  // Only the inventory store sheds; the others are sized for the load.
  for (const s of Object.values(shop.stores)) if (s !== shop.stores.inventory) s.maxQueueMs = Infinity;
  shop.startBackground(1000);
  const room = cfg.room ? new WaitingRoom({ clock, rng, units: w.units, admitPerSec: w.room.admitPerSec, lotteryMs: w.room.lotteryMs }) : null;
  if (room) shop.inventory.onExpire((sku, qty) => {
    for (let k = 0; k < qty; k++) room.failed();
  });
  const st = { startRequests: 0, startErrors: 0, payRequests: 0, botUnits: 0, humanUnits: 0, soldOutAtMs: null, sold99AtMs: null, firstSaleMs: null, lastSaleMs: 0, abandoned: 0, refreshed: 0, duplicates: 0, pageUnavailable: 0, waits: [], soldOutWaits: [], serverMs: [] };
  let sold = 0;
  // The product page reads availability from a cache refreshed every
  // pageCacheMs (one read of the counters for everyone, not one per
  // shopper). When it shows 0, the Buy button is off and no checkout
  // starts; "all in carts" may come back when holds expire.
  const page = { available: w.units, at: -Infinity };
  const pageAvailable = () => {
    const now = clock.now();
    if (now - page.at >= w.pageCacheMs) {
      page.available = shop.inventory.totals('sku-flash').available;
      page.at = now;
    }
    return page.available;
  };
  const shopper = (user, bot, device) => {
    shop.stores.carts.seed(`cart:u:${user}`, { lines: [{ sku: 'sku-flash', qty: 1, shownCents: 12_900, priceVersion: 1, addedAt: 0 }], mergedGuests: [], checkedOut: [], updatedAt: 0 });
    let serverMs = 0;
    const finish = (bought) => {
      if (!room) return;
      if (bought) room.bought();
      else room.failed();
    };
    const begin = (attempt) => {
      // With a waiting room the room is the gate: an admitted shopper goes straight to checkout.
      if (room || pageAvailable() > 0) return sendStart(`${user}-${attempt}`, attempt, 0);
      st.pageUnavailable++;
      return gaveUp(attempt);
    };
    // Sold out (or every unit in someone's checkout): without a queue some
    // people come back later and try again.
    const gaveUp = (attempt) => {
      if (!room && attempt === 1 && !bot && coin(user, 'refresh') * 100 < w.refreshPct) {
        st.refreshed++;
        return clock.after(w.refreshMinMs + coin(user, 'refresh-at') * (w.refreshMaxMs - w.refreshMinMs), () => begin(2));
      }
      finish(false);
    };
    const sendStart = (key, attempt, tries) => {
      st.startRequests++;
      const t0 = clock.now();
      timed(clock, w.startTimeoutMs, (cb) => shop.checkout.start({ userId: user, idempotencyKey: key, address: { region: 'TX', zip: '73301' } }, cb), (err, r) => {
        serverMs += clock.now() - t0;
        if (!err) {
          if (!bot && coin(user, 'abandon') * 100 < w.abandonPct) {
            st.abandoned++;
            return; // the hold expires (or never does, without a TTL)
          }
          return clock.after(bot ? w.botPayMs : w.payThinkBaseMs - w.payThinkMeanMs * Math.log(1 - coin(user, 'think')), () => sendPay(r.checkoutId, 0));
        }
        if (['BUSY', 'TIMEOUT', 'IN_PROGRESS'].includes(err.code)) {
          if (err.code !== 'IN_PROGRESS') st.startErrors++;
          const max = bot ? w.botRetries : w.humanRetries;
          if (tries < max) return clock.after(bot ? 100 : 1000 * (tries + 1), () => sendStart(key, attempt, tries + 1));
          return finish(false);
        }
        gaveUp(attempt);
      });
    };
    const sendPay = (checkoutId, tries) => {
      st.payRequests++;
      const t0 = clock.now();
      timed(clock, w.payTimeoutMs, (cb) => shop.checkout.pay({ checkoutId, userId: user, card: coin(user, 'card') * 100 < w.declinedPct ? 'declined' : 'ok' }, cb), (err) => {
        serverMs += clock.now() - t0;
        if (!err) {
          sold++;
          if (bot) st.botUnits++;
          else st.humanUnits++;
          st.serverMs.push(serverMs);
          const now = clock.now();
          if (st.firstSaleMs === null) st.firstSaleMs = now;
          st.lastSaleMs = now;
          if (sold === w.units) st.soldOutAtMs = now;
          if (sold === Math.ceil(0.99 * w.units)) st.sold99AtMs = now;
          return finish(true);
        }
        if (['BUSY', 'TIMEOUT', 'IN_PROGRESS'].includes(err.code) && tries < 3) return clock.after(500, () => sendPay(checkoutId, tries + 1));
        finish(false);
      });
    };
    if (!room) return begin(1);
    const j = room.join(user, device, (turn, waitedMs) => {
      if (turn === 'admitted') {
        st.waits.push(waitedMs);
        begin(1);
      } else st.soldOutWaits.push(waitedMs);
    });
    if (!j.ok) st.duplicates++;
  };
  for (let b = 0; b < w.bots; b++) {
    const at = rng() * w.botWindowMs;
    for (let a = 0; a < w.accountsPerBot; a++) clock.after(at + a, () => shopper(`bot${b}x${a}`, true, `dev-bot${b}`));
  }
  for (let h = 0; h < w.humans; h++) {
    const at = Math.min(expo(rng, w.humanArrivalMeanMs), 120_000);
    clock.after(at, () => shopper(`p${h}`, false, `dev-p${h}`));
  }
  clock.run(w.durationSec * 1000);
  shop.stopBackground();
  room?.stop();
  clock.run(w.durationSec * 1000 + 30_000);

  const t = shop.inventory.totals('sku-flash');
  const parts = shop.stores.inventory.partitionStats();
  const invOps = parts.reduce((s, p) => s + p.ops, 0);
  const start = shop.checkout.steps.summary({ step: 'start' });
  const pay = shop.checkout.steps.summary({ step: 'pay' });
  const comp = shop.checkout.compensations;
  return {
    config: cfg.config, shoppers: w.humans + w.bots * w.accountsPerBot, startRequests: st.startRequests, orders: shop.orders.stats.created,
    unitsSold: t.sold, oversold: t.oversold, unsold: Math.max(0, w.units - t.sold), heldAtEnd: t.held,
    soldOutSec: st.soldOutAtMs === null ? null : r2(st.soldOutAtMs / 1000),
    sold99Sec: st.sold99AtMs === null ? null : r2(st.sold99AtMs / 1000),
    unitsPerSec: st.sold99AtMs ? Math.round((Math.ceil(0.99 * w.units) * 1000) / st.sold99AtMs) : Math.round((t.sold * 1000) / Math.max(1, st.lastSaleMs)),
    startErrorPct: pct(st.startErrors, st.startRequests), storeRejected: shop.stores.inventory.rejected,
    startP50Ms: r2(start.p50 * 1000), startP99Ms: r2(start.p99 * 1000), payP99Ms: r2(pay.p99 * 1000),
    checkoutP50Ms: r2(percentile(st.serverMs, 50)), checkoutP99Ms: r2(percentile(st.serverMs, 99)),
    botSharePct: pct(st.botUnits, st.botUnits + st.humanUnits), botShareOfShoppersPct: pct(w.bots * w.accountsPerBot, w.humans + w.bots * w.accountsPerBot),
    hottestPartitionPct: pct(Math.max(...parts.map((p) => p.ops)), invOps), partitionsUsed: parts.filter((p) => p.ops > 0).length,
    reservationExpiries: shop.checkout.stats.expiredSagas, expiredHolds: shop.inventory.stats.expired, compensations: comp.void_auth + comp.uncommit_stock + comp.release_stock,
    abandoned: st.abandoned, refreshed: st.refreshed, pageSoldOut: st.pageUnavailable,
    admittedWaitP50Sec: room ? r2(percentile(st.waits, 50) / 1000) : null, admittedWaitP99Sec: room ? r2(percentile(st.waits, 99) / 1000) : null,
    // null with a room: nobody was ever told (they wait for units that never come back).
    soldOutAnswerP50Sec: room && st.soldOutWaits.length ? r2(percentile(st.soldOutWaits, 50) / 1000) : null,
    stillWaitingAtEnd: room ? room.waiting : 0,
    deviceDuplicates: st.duplicates,
  };
}

/** Everything `make load-test` prints and load_test.json holds. */
export function runAll() {
  const day = DAY_CONFIGS.map((c, i) => {
    const r = runDay(c.options, DAY, { steps: i === DAY_CONFIGS.length - 1 });
    return { ...r, row: { ...r.row, config: c.config } };
  });
  return {
    workload: { day: DAY, flash: FLASH },
    normalDay: day.map((d) => d.row),
    steps: day[day.length - 1].steps,
    flashSale: FLASH_CONFIGS.map((c) => runFlash(c)),
  };
}
