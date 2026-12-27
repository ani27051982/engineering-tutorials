/**
 * Orders, "my orders", fulfilment and capture on shipment.
 *
 * - Orders are partitioned **by order id** (`order:{orderId}`): writes
 *   spread evenly and an order is one record. Creating an order is one
 *   atomic update that writes the order and appends `OrderCreated` to
 *   the partition's outbox (`outbox: false` is the dual write: write the
 *   order, then publish; a crash in between loses the event).
 * - "My orders" needs the orders **by user id**, a different partition
 *   key, so it is a secondary index `uorders:{userId}` in another store,
 *   built by a consumer of `OrderCreated`: eventually consistent. Right
 *   after checkout the index may not have the new order yet. The fix is
 *   **read-your-writes** with a client token: the client sends the id of
 *   the last order it created (`X-Last-Order-Id`), and if the index does not
 *   have it yet the service reads that order from its primary partition
 *   and adds it to the list.
 * - Fulfilment consumes `OrderCreated`, creates one shipment per
 *   warehouse, ships it, and **captures** that shipment's share of the
 *   authorization (idempotency key `cap:{shipmentId}`, shipment id
 *   `{orderId}:{warehouse}`). Its inbox skips a
 *   duplicate delivery; without it a duplicate event ships twice.
 * @module orders
 *
 * Author: Animesh Kumar Dubey
 */

import { Inbox } from './events.js';
import { silentLogger } from './log.js';
import { copy, untilDone } from './store.js';

export class OrderService {
  /**
   * @param {object} o
   * @param {import('./store.js').PartitionedStore} o.store orders by order id
   * @param {import('./store.js').PartitionedStore} o.index user order index by user id
   * @param {import('./events.js').EventBus} o.bus
   * @param {boolean} [o.outbox] false: dual write
   * @param {() => boolean} [o.crashAfterWrite] fault injection: the process dies after the order write
   * @param {boolean} [o.inbox] dedupe in the index consumer
   */
  constructor({ store, index, bus, outbox = true, crashAfterWrite = () => false, inbox = true }) {
    Object.assign(this, { store, index, bus, outbox, crashAfterWrite });
    this.inbox = new Inbox(inbox);
    this.stats = { created: 0, replays: 0, crashes: 0, rywMerged: 0, indexed: 0 };
    bus.subscribe('OrderCreated', 'user-orders-index', (e) => {
      if (!this.inbox.first(e.eventId)) return;
      // The inbox has marked the event as handled, so nobody sends it again:
      // the write is repeated until the index has the order.
      untilDone(this.index.clock, (cb) => this.index.update(`uorders:${e.userId}`, (cur) => {
        const list = cur?.value ?? [];
        if (list.includes(e.orderId)) return { result: false };
        list.push(e.orderId);
        return { set: list, result: true };
      }, cb), () => {
        this.stats.indexed++;
      });
    });
  }

  /** The event written with the order. */
  static createdEvent(order) {
    return {
      type: 'OrderCreated', eventId: `evt-${order.orderId}-created`, orderId: order.orderId, userId: order.userId,
      checkoutId: order.checkoutId, totalCents: order.totalCents, auth: order.auth, shipments: order.shipments, requestId: order.requestId,
    };
  }

  /**
   * Creates the order (idempotent: the same order id returns the stored one).
   * @param {object} order
   * @param {(err: Error|null, r?: {order: object, replay: boolean, crashed?: boolean}) => void} cb
   *   err.code FENCED: recovery gave this checkout up, the order must not be made any more
   */
  create(order, cb) {
    const ev = OrderService.createdEvent(order);
    this.store.update(`order:${order.orderId}`, (cur) => {
      if (cur?.value.fenced) return { result: { fenced: true } };
      if (cur) return { result: { order: cur.value, replay: true } };
      return { set: order, emit: this.outbox ? [ev] : [], result: { order, replay: false } };
    }, (err, r) => {
      if (err) return cb(err);
      if (r.fenced) return cb(Object.assign(new Error('this order id was given up'), { code: 'FENCED' }));
      if (r.replay) {
        this.stats.replays++;
        return cb(null, r);
      }
      this.stats.created++;
      if (this.crashAfterWrite()) {
        this.stats.crashes++;
        // With the outbox the event is already durable; with a dual write it is gone.
        return cb(null, { ...r, crashed: true });
      }
      if (!this.outbox) this.bus.publish(ev);
      cb(null, r);
    });
  }

  /**
   * Recovery's question "does the order exist?", asked so that the answer
   * stays true: if it does not, a tombstone is left under its id, and an
   * orchestrator that was only slow, not dead, can no longer create it.
   * @param {(err: Error|null, order?: object|null) => void} cb
   */
  getOrFence(orderId, cb) {
    this.store.update(`order:${orderId}`, (cur) => {
      if (cur) return { result: cur.value.fenced ? null : copy(cur.value) };
      return { set: { orderId, fenced: true }, result: null };
    }, cb);
  }

  get(orderId, cb) {
    this.store.get(`order:${orderId}`, (err, rec) => cb(err, rec && !rec.value.fenced ? rec.value : null));
  }

  /**
   * The user's orders from the index; with `lastOrderId`, read-your-writes.
   * @returns via cb: {orders: string[], source: 'index'|'index+primary', missing: boolean}; missing: this user has no order `lastOrderId`
   */
  myOrders(userId, lastOrderId, cb) {
    this.index.get(`uorders:${userId}`, (err, rec) => {
      if (err) return cb(err);
      const list = rec?.value ?? [];
      if (!lastOrderId || list.includes(lastOrderId)) return cb(null, { orders: list, source: 'index', missing: false });
      this.get(lastOrderId, (e, order) => {
        if (e) return cb(e);
        if (!order || order.userId !== userId) return cb(null, { orders: list, source: 'index', missing: true });
        this.stats.rywMerged++;
        cb(null, { orders: [...list, lastOrderId], source: 'index+primary', missing: false });
      });
    });
  }
}

export class Fulfilment {
  /**
   * @param {object} o
   * @param {import('./events.js').EventBus} o.bus
   * @param {{after(ms: number, fn: Function): any}} o.clock
   * @param {import('./payments.js').PaymentGateway} o.gateway
   * @param {import('./store.js').PartitionedStore} o.orders the order store (status updates)
   * @param {number} [o.shipDelayMs] Infinity: ship only on shipAll()
   * @param {boolean} [o.inbox]
   * @param {object} [o.log]
   */
  constructor({ bus, clock, gateway, orders, shipDelayMs = Infinity, inbox = true, log = silentLogger }) {
    Object.assign(this, { bus, clock, gateway, orders, shipDelayMs, log });
    this.inbox = new Inbox(inbox);
    this.pending = [];
    this.shippedIds = new Map(); // shipmentId -> times shipped
    this.capturedIds = new Set();
    this.stats = { shipments: 0, shipped: 0, shippedTwice: 0, captured: 0, capturedCents: 0, captureRefused: 0, emails: 0 };
    this.listeners = [];
    bus.subscribe('OrderCreated', 'fulfilment', (e) => this.#onCreated(e));
  }

  /** `fn(shipment)` after each capture. */
  onCaptured(fn) {
    this.listeners.push(fn);
  }

  #onCreated(e) {
    if (!this.inbox.first(e.eventId)) return;
    this.stats.emails++;
    for (const s of e.shipments) {
      const sh = { shipmentId: `${e.orderId}:${s.wh}`, orderId: e.orderId, wh: s.wh, amountCents: s.amountCents, auth: e.auth, requestId: e.requestId };
      this.stats.shipments++;
      if (Number.isFinite(this.shipDelayMs)) this.clock.after(this.shipDelayMs, () => this.ship(sh));
      else this.pending.push(sh);
    }
  }

  /** Ships every pending shipment now; @returns {number} */
  shipAll() {
    const all = this.pending;
    this.pending = [];
    for (const s of all) this.ship(s);
    return all.length;
  }

  /** Ships one shipment and captures its amount. */
  ship(s) {
    const n = (this.shippedIds.get(s.shipmentId) ?? 0) + 1;
    this.shippedIds.set(s.shipmentId, n);
    this.stats.shipped++;
    if (n > 1) this.stats.shippedTwice++;
    this.gateway.capture(s.auth, `cap:${s.shipmentId}`, s.amountCents, (err, r) => {
      const ids = { requestId: s.requestId, orderId: s.orderId, shipmentId: s.shipmentId, amountCents: s.amountCents, provider: s.auth.provider };
      if (err || r.status !== 'captured') {
        // The goods left and the money did not come: a person has to look.
        this.stats.captureRefused++;
        this.log.error('capture refused', { ...ids, reason: r?.reason ?? err?.code });
        return;
      }
      this.log.info('payment captured', { ...ids, replay: Boolean(r.replay) });
      // Counted per shipment, not per answer: after a lost response the
      // retry reports a replay, but it is the first we hear of the money.
      if (!this.capturedIds.has(s.shipmentId)) {
        this.capturedIds.add(s.shipmentId);
        this.stats.captured++;
        this.stats.capturedCents += s.amountCents;
      }
      untilDone(this.clock, (cb) => this.orders.update(`order:${s.orderId}`, (cur) => {
        if (!cur) return { result: false };
        const o = cur.value;
        o.captured = o.captured ?? {};
        o.captured[s.wh] = s.amountCents;
        o.status = Object.keys(o.captured).length === o.shipments.length ? 'shipped' : 'partially_shipped';
        return { set: o, result: true };
      }, cb), () => {});
      for (const l of this.listeners) l(s);
    });
  }
}
