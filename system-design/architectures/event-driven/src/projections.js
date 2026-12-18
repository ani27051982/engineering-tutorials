/**
 * Read models built from events.
 *
 * `OrderView` answers `GET /orders/{id}`. It reads four topics (orders,
 * payments, kitchen, dispatch); the bus keeps order inside each partition
 * of each topic but not across topics, so the view can see FoodReady
 * before PaymentAuthorized when its payments consumer is behind. Each
 * event carries the order version it moves the order to, and the view
 * applies them strictly in version order:
 *
 *   version <= current       a duplicate: ignored
 *   version == current + 1   applied, then any parked successors
 *   version >  current + 1   parked until the gap is filled
 *
 * So duplicates and reordering never show a wrong status (the naive view,
 * which applies whatever arrives, does: see `NaiveView` and the anomaly
 * test). The cost: the view is eventually consistent, and a client that
 * just placed an order may not find it yet (read your own writes, handled
 * by the HTTP layer).
 *
 * `AnalyticsProjection` counts orders, value per city and currency,
 * deliveries and cancellations. It deduplicates by (order, event type) and
 * can be thrown away and rebuilt by replaying the log from the start.
 * @module projections
 *
 * @author Animesh Kumar Dubey
 */

import { CITIES, STATUS, STEP } from './events.js';

/** Statuses in the order shown by the API. */
const TERMINAL = new Set(['DELIVERED', 'CANCELLED']);

export class OrderView {
  /**
   * @param {object} o
   * @param {{now(): number}} o.clock
   * @param {(event: object) => object} o.details order details for OrderPlaced (schema reader or call-back)
   * @param {(event: object, lagMs: number, flowMs: number|null) => void} [o.onApplied]
   */
  constructor({ clock, details, onApplied = () => {} }) {
    Object.assign(this, { clock, details, onApplied });
    this.orders = new Map();
    this.pending = new Map();
    this.stats = { applied: 0, duplicates: 0, parked: 0, unparked: 0, ignored: 0 };
  }

  /**
   * @param {object} event
   * @param {{ts: number}} [record] the bus record (publish time, for lag)
   * @returns {'applied'|'duplicate'|'parked'|'ignored'}
   */
  apply(event, record) {
    if (!STATUS[event.type]) {
      this.stats.ignored++;
      return 'ignored';
    }
    const id = event.key;
    const cur = this.orders.get(id)?.version ?? 0;
    const v = event.orderVersion;
    if (v <= cur) {
      this.stats.duplicates++;
      return 'duplicate';
    }
    const ts = record?.ts ?? this.clock.now();
    if (v > cur + 1) {
      let p = this.pending.get(id);
      if (!p) this.pending.set(id, (p = new Map()));
      if (p.has(v)) {
        this.stats.duplicates++;
        return 'duplicate';
      }
      p.set(v, { event, ts });
      this.stats.parked++;
      return 'parked';
    }
    this.#applyOne(event, ts);
    const p = this.pending.get(id);
    if (p) {
      let o = this.orders.get(id);
      while (p.has(o.version + 1)) {
        const x = p.get(o.version + 1);
        p.delete(o.version + 1);
        this.#applyOne(x.event, x.ts);
        this.stats.unparked++;
        o = this.orders.get(id);
      }
      if (p.size === 0) this.pending.delete(id);
    }
    return 'applied';
  }

  #applyOne(event, ts) {
    const now = this.clock.now();
    let o = this.orders.get(event.key);
    if (event.type === 'OrderPlaced') {
      const d = this.details(event); // may throw: nothing is changed then
      o = {
        orderId: event.key, status: 'PLACED', version: 0, customerId: d.customerId ?? null, restaurantId: d.restaurantId ?? null,
        city: d.city ?? null, items: d.items ?? null, total: d.total ?? null, currency: d.currency ?? null, courierId: null,
        correlationId: event.correlationId, placedTs: ts, history: [],
      };
      this.orders.set(event.key, o);
    }
    o.version = event.orderVersion;
    o.status = STATUS[event.type];
    if (event.data?.courierId) o.courierId = event.data.courierId;
    o.updatedTs = now;
    o.history.push({ type: event.type, version: event.orderVersion, lagMs: Math.round((now - ts) * 100) / 100 });
    this.stats.applied++;
    this.onApplied(event, now - ts, TERMINAL.has(o.status) ? now - o.placedTs : null);
  }

  /** @returns {object|null} a copy of the order as the read model sees it */
  get(orderId) {
    const o = this.orders.get(orderId);
    if (!o) return null;
    return {
      orderId: o.orderId, status: o.status, version: o.version, customerId: o.customerId, restaurantId: o.restaurantId, city: o.city,
      items: o.items, total: o.total, currency: o.currency, courierId: o.courierId, correlationId: o.correlationId,
      history: o.history.map((h) => ({ ...h })),
    };
  }

  /** Orders whose next event is missing (parked successors waiting). */
  gaps() {
    return [...this.pending.entries()].map(([id, p]) => ({ orderId: id, have: this.orders.get(id)?.version ?? 0, waiting: [...p.keys()].sort((a, b) => a - b) }));
  }
}

/**
 * The anti-pattern, kept for the anomaly test: apply events in arrival
 * order, last one wins. A duplicate or a late event moves the status back.
 */
export class NaiveView {
  constructor() {
    this.orders = new Map();
    this.stats = { applied: 0, regressions: 0 };
  }

  apply(event) {
    if (!STATUS[event.type]) return;
    const o = this.orders.get(event.key) ?? { status: null, step: 0 };
    if (STEP[event.type] < o.step) this.stats.regressions++;
    o.status = STATUS[event.type];
    o.step = STEP[event.type];
    this.orders.set(event.key, o);
    this.stats.applied++;
  }

  get(orderId) {
    return this.orders.get(orderId) ?? null;
  }
}

const BIT = { OrderPlaced: 1, PaymentAuthorized: 2, PaymentFailed: 4, OrderAccepted: 8, OrderCancelled: 16, FoodReady: 32, CourierAssigned: 64, OrderDelivered: 128 };

/**
 * Business counters, rebuildable from the log. Every update is a sum, so
 * the order in which events arrive does not matter (only duplicates do):
 * a projection whose updates commute needs no version checks.
 */
export class AnalyticsProjection {
  /**
   * @param {object} o
   * @param {(event: object) => object} o.details OrderPlaced details (needs city, currency, totalCents)
   * @param {boolean} [o.dedupe=true] false: the naive counter that double counts redeliveries
   */
  constructor({ details, dedupe = true }) {
    this.details = details;
    this.dedupe = dedupe;
    this.seen = new Map();
    this.stats = { applied: 0, duplicates: 0 };
    this.state = {
      orders: 0, paymentsDeclined: 0, cancelled: 0, delivered: 0,
      valueCents: { EUR: 0, GBP: 0 },
      byCity: Object.fromEntries(CITIES.map((c) => [c.city, { orders: 0, valueCents: 0 }])),
    };
  }

  apply(event) {
    const bit = BIT[event.type];
    if (!bit) return 'ignored';
    if (this.dedupe) {
      const m = this.seen.get(event.key) ?? 0;
      if (m & bit) {
        this.stats.duplicates++;
        return 'duplicate';
      }
      if (event.type === 'OrderPlaced') this.#placed(event);
      this.seen.set(event.key, m | bit);
    } else if (event.type === 'OrderPlaced') this.#placed(event);
    const s = this.state;
    if (event.type === 'PaymentFailed') s.paymentsDeclined++;
    else if (event.type === 'OrderCancelled') s.cancelled++;
    else if (event.type === 'OrderDelivered') s.delivered++;
    this.stats.applied++;
    return 'applied';
  }

  #placed(event) {
    const d = this.details(event);
    const s = this.state;
    const cents = Number.isInteger(d.totalCents) ? d.totalCents : Math.round((d.total ?? 0) * 100);
    const currency = d.currency ?? 'EUR';
    s.orders++;
    s.valueCents[currency] = (s.valueCents[currency] ?? 0) + cents;
    const c = s.byCity[d.city] ?? (s.byCity[d.city] = { orders: 0, valueCents: 0 });
    c.orders++;
    c.valueCents += cents;
  }

  /** A plain, stable copy (for comparisons and the API). */
  snapshot() {
    return JSON.parse(JSON.stringify(this.state));
  }
}
