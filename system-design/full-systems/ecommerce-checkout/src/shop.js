/**
 * Wires the services of the shop together on one clock. The HTTP service
 * builds one on real timers; the simulation and the tests build many on
 * virtual clocks, with different options, and drive the same code.
 *
 *   stores (partitioned key-value, consistent-hash ring)
 *     carts      cart:u:{userId} / cart:g:{guestId}    by user (or guest) id
 *     inventory  stock:{sku}:{wh}:b{i}                 by sku, warehouse, bucket
 *     checkouts  chk:{checkoutId}                      the saga log, by checkout id
 *     orders     order:{orderId} + outbox              by order id
 *     index      uorders:{userId}                      "my orders", by user id
 *     promos     promo:{code}:{userId}, limit:{sku}:{userId}   per-user limits: promotion uses, units of a limited product
 *
 *   services: catalog, carts, inventory, promotions ledger, payment
 *   gateway (processors A and B), orders, outbox relay, event bus,
 *   fulfilment (ship and capture), checkout saga, slot pool + degrader.
 * @module shop
 *
 * Author: Animesh Kumar Dubey
 */

import { CartService } from './cart.js';
import { Catalog, WAREHOUSES } from './catalog.js';
import { CheckoutService } from './checkout.js';
import { mulberry32 } from './clock.js';
import { Degrader, SlotPool } from './degrade.js';
import { EventBus, OutboxRelay } from './events.js';
import { Inventory } from './inventory.js';
import { silentLogger } from './log.js';
import { Fulfilment, OrderService } from './orders.js';
import { faultSchedule, PaymentGateway, PaymentProvider } from './payments.js';
import { PromoLedger, PurchaseLedger } from './promotions.js';
import { PartitionedStore } from './store.js';

/** Default stock: plenty of most items, a few scarce ones, the flash item in buckets. */
export const DEFAULT_STOCK = [
  ...['sku-tee', 'sku-socks', 'sku-mug', 'sku-cap', 'sku-bottle', 'sku-hoodie'].flatMap((sku) => WAREHOUSES.map((wh) => [sku, wh, 5000, 1])),
  ['sku-lamp', 'w-east', 40, 1], ['sku-lamp', 'w-central', 40, 1], ['sku-lamp', 'w-west', 40, 1],
  ['sku-sneaker', 'w-west', 80, 1],
  ['sku-flash', 'w-central', 300, 16],
];

/** Default options: every safety piece on. */
export const SAFE = Object.freeze({
  idempotency: true, compensate: true, revalidate: true, reservationTtlMs: 15 * 60_000, inventoryMode: 'holds', probe: true,
  outbox: true, inbox: true, promoAtomic: true, casWrites: true, mergeMarker: true,
  statusQuery: true, fallback: true, voidOnGiveUp: true, breaker: true, paymentTimeoutMs: 2000, degrade: true,
});

/**
 * @param {object} o
 * @param {object} o.clock SimClock or realClock
 * @param {() => number} [o.rng]
 * @param {(prefix: string) => string} [o.newId]
 * @param {object} [o.options] see SAFE plus: slots, shipDelayMs, abandonAfterMs, dupRate, crashAfterWriteRate, faults {A, B}, stock
 * @param {object} [o.latency] netMs, serviceMs, inventoryServiceMs, maxQueueMs, payMs(), pricingMs(), taxMs(), recsMs, relayDelayMs, busDeliveryMs
 * @param {object} [o.logger]
 * @param {number} [o.maxSamples] latency samples kept per step
 */
export function createShop({ clock, rng = mulberry32(1), newId, options = {}, latency = {}, logger = silentLogger, maxSamples } = {}) {
  const o = { ...SAFE, slots: 200, shipDelayMs: Infinity, abandonAfterMs: 30 * 60_000, dupRate: 0, crashAfterWriteRate: 0, faults: {}, stock: DEFAULT_STOCK, partitions: {}, ...options };
  const l = {
    netMs: 0, serviceMs: 0, inventoryServiceMs: null, maxQueueMs: Infinity, relayDelayMs: 5, busDeliveryMs: 1,
    payMs: () => 2, pricingMs: () => 0, taxMs: () => 0, recsMs: 0, ...latency,
  };
  let seq = 0;
  const ids = newId ?? ((prefix) => `${prefix}-${(++seq).toString(36)}`);
  const store = (name, partitions, extra = {}) => new PartitionedStore({ clock, name, partitions: o.partitions[name] ?? partitions, netMs: l.netMs, serviceMs: l.serviceMs, maxQueueMs: l.maxQueueMs, ...extra });
  const stores = {
    carts: store('carts', 8),
    inventory: store('inventory', 16, { serviceMs: l.inventoryServiceMs ?? l.serviceMs }),
    checkouts: store('checkouts', 8),
    orders: store('orders', 8),
    index: store('index', 8),
    promos: store('promos', 4),
  };
  const catalog = new Catalog();
  const bus = new EventBus({ clock, deliveryMs: l.busDeliveryMs, dupRate: o.dupRate, rng });
  const relay = new OutboxRelay({ store: stores.orders, bus, clock, delayMs: l.relayDelayMs });
  const events = { abandoned: 0 };
  const carts = new CartService({
    store: stores.carts, catalog, clock, casWrites: o.casWrites, mergeMarker: o.mergeMarker, abandonAfterMs: o.abandonAfterMs,
    emit: (e) => {
      events.abandoned++;
      bus.publish({ ...e, eventId: `evt-${e.cartKey}-${e.cartId}-abandoned-${e.version}` });
    },
  });
  const inventory = new Inventory({ store: stores.inventory, clock, ttlMs: o.reservationTtlMs, mode: o.inventoryMode, probe: o.probe });
  for (const [sku, wh, units, buckets] of o.stock) inventory.stock(sku, wh, units, buckets);
  const promoLedger = new PromoLedger({ store: stores.promos, atomic: o.promoAtomic });
  const purchaseLedger = new PurchaseLedger({ store: stores.promos });
  const providers = ['A', 'B'].map((name) => new PaymentProvider({ name, clock, latencyMs: l.payMs, faults: o.faults[name] ? faultSchedule(rng, o.faults[name]) : undefined }));
  const log = logger;
  const payments = new PaymentGateway({
    providers, clock, timeoutMs: o.paymentTimeoutMs, statusQuery: o.statusQuery, fallback: o.fallback, voidOnGiveUp: o.voidOnGiveUp, breaker: o.breaker,
    log: (e) => log.warn(e.msg, e),
  });
  const orders = new OrderService({ store: stores.orders, index: stores.index, bus, outbox: o.outbox, inbox: o.inbox, crashAfterWrite: () => o.crashAfterWriteRate > 0 && rng() < o.crashAfterWriteRate });
  const fulfilment = new Fulfilment({ bus, clock, gateway: payments, orders: stores.orders, shipDelayMs: o.shipDelayMs, inbox: o.inbox, log });
  const pool = new SlotPool(o.slots, clock);
  const degrader = new Degrader({ clock, pool, enabled: o.degrade });
  const shop = { clock, rng, options: o, latency: l, stores, catalog, bus, relay, carts, inventory, promoLedger, purchaseLedger, providers, payments, orders, fulfilment, pool, degrader, log, events, newId: ids };
  shop.checkout = new CheckoutService({ shop, options: { ...o, maxSamples } });

  /** Background jobs: expiry sweeps, abandoned carts, stuck sagas, authorizations that lapse at the processors. */
  let bg = null;
  shop.startBackground = (everyMs = 1000) => {
    let n = 0;
    const tick = () => {
      n++;
      inventory.sweep();
      shop.checkout.sweepExpired();
      if (n % 10 === 0) carts.sweepAbandoned();
      if (n % 5 === 0) shop.checkout.recover();
      if (n % 600 === 0) for (const p of providers) p.expireAuths();
      bg = clock.after(everyMs, tick);
    };
    bg = clock.after(everyMs, tick);
  };
  shop.stopBackground = () => {
    if (bg) clock.cancel(bg);
    bg = null;
  };

  /** Recommendations for a product page: needs a slot unless degraded. */
  shop.recommendations = (cb) => {
    if (!degrader.allowRecommendations()) {
      degrader.stats.recsDegraded++;
      return cb(null, { degraded: true, items: ['sku-tee', 'sku-mug', 'sku-cap'] });
    }
    if (!pool.acquire()) {
      degrader.stats.recsShed++;
      return cb(Object.assign(new Error('no slot'), { code: 'SHED' }));
    }
    clock.after(l.recsMs, () => {
      pool.release();
      degrader.stats.recsServed++;
      cb(null, { degraded: false, items: ['sku-hoodie', 'sku-socks', 'sku-bottle'] });
    });
  };

  /** Runs a checkout call inside a slot (503 SHED when none is free). */
  shop.withSlot = (fn, cb) => {
    degrader.check();
    if (!pool.acquire()) return cb(Object.assign(new Error('no slot'), { code: 'SHED', status: 503, toJSON: () => ({ error: 'SHED', message: 'overloaded, retry' }) }));
    let held = true;
    const release = () => {
      if (held) pool.release();
      held = false;
    };
    try {
      fn((err, r) => {
        release();
        cb(err, r);
      });
    } catch (err) {
      release(); // a call that throws must not keep its slot
      throw err;
    }
  };

  /** Invariants an auditor checks at the end of a run. */
  shop.audit = () => {
    const inv = inventory.allTotals();
    let lostEvents = 0;
    for (const [k, rec] of stores.orders.entries()) {
      if (!k.startsWith('order:') || rec.value.fenced) continue;
      if (!bus.publishedIds.has(`evt-${k.slice(6)}-created`)) lostEvents++;
    }
    const holds = payments.openHolds();
    return {
      oversold: inv.oversold, heldUnits: inv.held, committedUnits: inv.committed, soldUnits: inv.sold,
      lostEvents: lostEvents - stores.orders.outboxPending, outboxPending: stores.orders.outboxPending,
      openAuths: holds.count, openAuthCents: holds.cents, shippedTwice: fulfilment.stats.shippedTwice,
    };
  };
  return shop;
}
