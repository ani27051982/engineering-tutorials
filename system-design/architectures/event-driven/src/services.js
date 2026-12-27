/**
 * The services of the order flow. Each one owns its data and talks to the
 * others only through the bus:
 *
 *   order        POST /orders writes the order and publishes OrderPlaced;
 *                once per Idempotency-Key; cancels an order whose payment
 *                failed (compensation)
 *   payment      charges the order once, publishes PaymentAuthorized or PaymentFailed
 *   kitchen      accepts and cooks a paid order: OrderAccepted, FoodReady
 *   dispatch     assigns a courier and delivers: CourierAssigned, OrderDelivered
 *   notification pushes to the customer (courier assigned, delivered, cancelled)
 *   orchestrator (orchestration only) owns the flow and sends commands
 *
 * Every handler is idempotent (a set of orders it already handled), so a
 * duplicate delivery changes nothing. The events of an effect are
 * remembered with it until they are published (`send`), so a publish that
 * fails is made good by the retry, without a second effect. All of this is
 * in memory and shared by the members of a group; in production the marks,
 * the service's data and the outgoing events go into one transaction of its
 * database. Where a service needs order details
 * it either reads them from the event (event-carried state transfer, the
 * "state" style), keeps a local copy from earlier events (the kitchen), or
 * calls the order service back (the thin "notification" style), which
 * couples it to the order service being up.
 * @module services
 *
 * @author Animesh Kumar Dubey
 */

import { hashKey } from './bus.js';
import { TransientError } from './consumer.js';
import { causedBy, CURRENCY_OF, eventBytes, makeEvent, round2, TOPIC_OF } from './events.js';
import { IDEMPOTENCY_KEY, IdempotencyKeys } from './idempotency.js';
import { silentLogger } from './log.js';
import { SchemaError } from './schema.js';

/** Bad input from a client (HTTP 400). */
export class ValidationError extends Error {
  constructor(problems) {
    super(problems.join('; '));
    this.problems = problems;
  }
}

/**
 * Publishes events of one service: checks them against the registry,
 * measures their size, logs them and (to model a producer that retries
 * after a lost acknowledgement) sometimes writes the same event twice.
 */
export class Producer {
  /**
   * @param {object} o
   * @param {import('./bus.js').EventBus} o.bus
   * @param {import('./schema.js').SchemaRegistry} o.registry
   * @param {string} o.name service name
   * @param {boolean} [o.validate] check every event against its schema (the registry-aware serializer)
   * @param {number} [o.duplicateRate] share of publishes written twice
   * @param {() => number} [o.rand]
   * @param {object} [o.logger]
   */
  constructor({ bus, registry, name, validate = true, duplicateRate = 0, rand = Math.random, logger = silentLogger }) {
    Object.assign(this, { bus, registry, name, validate, duplicateRate, rand, logger });
    this.stats = { published: 0, bytes: 0, duplicates: 0, rejected: 0 };
  }

  /**
   * @param {object} event
   * @param {{skipValidation?: boolean}} [o] a legacy writer that bypasses the registry
   */
  publish(event, { skipValidation = false } = {}) {
    if (this.validate && !skipValidation) {
      const problems = this.registry.validate(event.type, event.version, event.data);
      if (problems.length) {
        this.stats.rejected++;
        throw new SchemaError(`${this.name} refused to publish ${event.type} v${event.version}: ${problems.join('; ')}`, problems);
      }
    }
    const bytes = eventBytes(event);
    const topic = TOPIC_OF[event.type];
    const rec = this.bus.publish(topic, event.key, event, { bytes });
    this.stats.published++;
    this.stats.bytes += bytes;
    if (this.logger.enabled) {
      this.logger.info('event published', {
        service: this.name, eventId: event.id, type: event.type, version: event.version, correlationId: event.correlationId,
        causationId: event.causationId, orderVersion: event.orderVersion, topic, partition: rec.partition, offset: rec.offset, bytes,
      });
    }
    if (this.duplicateRate > 0 && this.rand() < this.duplicateRate) {
      this.bus.publish(topic, event.key, event, { bytes });
      this.stats.duplicates++;
    }
    return rec;
  }
}

/** What every service is given. */
function base(o) {
  return {
    producer: o.producer, reader: o.reader, ids: o.ids, flow: o.flow ?? 'choreography', style: o.style ?? 'state',
    orderApi: o.orderApi ?? null, unsent: new Map(), stats: { handled: 0, duplicates: 0, callbacks: 0 },
  };
}

/**
 * Publishes the events of an effect that is already done and marked as
 * done. What could not be published stays in `unsent`: the error makes the
 * consumer retry the record, and `duplicate` then publishes the rest (the
 * same events, with the same ids).
 */
function send(svc, effect, events) {
  svc.unsent.set(effect, events);
  while (events.length) {
    svc.producer.publish(events[0]);
    events.shift();
  }
  svc.unsent.delete(effect);
}

/** A record whose effect is done: nothing to do, unless its events never left. */
function duplicate(svc, effect) {
  const events = svc.unsent.get(effect);
  if (events) send(svc, effect, events);
  else svc.stats.duplicates++;
}

/** Order details: from the event (state style) or by calling the order service back (notification style). */
function details(svc, event) {
  if (svc.style === 'notification') {
    svc.stats.callbacks++;
    return svc.orderApi.get(event.key);
  }
  return svc.reader.read(event);
}

/** The order service: the write side of an order, and the API others call back. */
export class OrderService {
  constructor(o) {
    Object.assign(this, base(o));
    this.clock = o.clock;
    this.orders = new Map();
    this.cancelled = new Set();
    this.keys = new IdempotencyKeys({ clock: o.clock, ...o.idempotency });
    /** Which OrderPlaced version the service writes (a deploy changes it). */
    this.writeVersion = o.writeVersion ?? 2;
    /** Write the breaking v3 (no `total`) instead of the compatible one. */
    this.breaking = false;
    /** The read API that thin events make everyone call. */
    this.readApiDown = false;
    this.stats.placed = 0;
    this.stats.replays = 0;
    this.stats.apiCalls = 0;
    this.stats.apiFailures = 0;
  }

  /** @returns {string[]} problems with a client's order */
  static validate(input) {
    const p = [];
    if (typeof input !== 'object' || input === null) return ['body must be a JSON object'];
    for (const f of ['customerId', 'restaurantId']) if (typeof input[f] !== 'string' || !/^[A-Za-z0-9_-]{1,40}$/.test(input[f])) p.push(`${f} must be 1 to 40 letters, digits, _ or -`);
    if (!Object.hasOwn(CURRENCY_OF, input.city)) p.push(`city must be one of ${Object.keys(CURRENCY_OF).join(', ')}`);
    if (!Array.isArray(input.items) || input.items.length === 0 || input.items.length > 20) p.push('items must be a list of 1 to 20 items');
    else {
      input.items.forEach((it, i) => {
        if (typeof it?.sku !== 'string' || !/^[A-Za-z0-9_-]{1,40}$/.test(it.sku)) p.push(`items[${i}].sku must be 1 to 40 letters, digits, _ or -`);
        if (!Number.isInteger(it?.qty) || it.qty < 1 || it.qty > 50) p.push(`items[${i}].qty must be an integer from 1 to 50`);
        if (typeof it?.price !== 'number' || !(it.price >= 0.01 && it.price <= 1000) || round2(it.price) !== it.price) p.push(`items[${i}].price must be a number from 0.01 to 1000 in whole cents`);
      });
    }
    return p;
  }

  /** The OrderPlaced data for one order in the version being written. */
  dataFor(order, version) {
    if (this.style === 'notification') return { orderId: order.orderId };
    const d = { orderId: order.orderId, customerId: order.customerId, restaurantId: order.restaurantId, city: order.city, items: order.items, total: order.total };
    if (version >= 2) Object.assign(d, { currency: order.currency, promoCode: order.promoCode });
    if (version >= 3) d.totalCents = order.totalCents;
    if (version >= 3 && this.breaking) delete d.total;
    return d;
  }

  /**
   * Stores the order and publishes OrderPlaced. In production the two must
   * be atomic: write both in one database transaction and let a relay
   * publish (the transactional outbox), or a crash in between loses the
   * event or invents one. Here a publish that fails takes the order back,
   * because the client gets an error for it.
   *
   * With an `idempotencyKey`, a repeat of an order that was placed returns
   * that order and publishes nothing. There is no await in here, so of two
   * equal requests at once the second always finds the first one finished,
   * and nothing can come between the order and the memory of its key. In
   * production the key goes into the same transaction, and its unique index
   * makes the second request wait or fail.
   * @param {object} input {customerId, restaurantId, city, items: [{sku, qty, price}], promoCode?}
   * @param {{correlationId?: string, poison?: boolean, idempotencyKey?: string}} [o] `poison`: a legacy writer that bypasses the registry and sends `items: null`
   * @returns {{order: object, event: object|null, correlationId: string, replayed: boolean}} `event` is null for a repeat
   * @throws {ValidationError|import('./idempotency.js').KeyReusedError}
   */
  place(input, { correlationId, poison = false, idempotencyKey } = {}) {
    const problems = OrderService.validate(input);
    const keyed = idempotencyKey !== undefined;
    if (keyed && (typeof idempotencyKey !== 'string' || !IDEMPOTENCY_KEY.test(idempotencyKey))) problems.push('Idempotency-Key must be 1 to 64 letters, digits, ., _, : or -');
    if (problems.length) throw new ValidationError(problems);
    const first = keyed ? this.keys.find(input, idempotencyKey) : null;
    if (first) {
      this.stats.replays++;
      return { ...first, event: null, replayed: true };
    }
    const orderId = this.ids.order();
    const total = round2(input.items.reduce((s, it) => s + it.qty * it.price, 0));
    const order = {
      orderId, customerId: input.customerId, restaurantId: input.restaurantId, city: input.city,
      items: input.items.map((it) => ({ sku: it.sku, qty: it.qty, price: it.price })), total, currency: CURRENCY_OF[input.city],
      promoCode: typeof input.promoCode === 'string' ? input.promoCode.slice(0, 20) : null, totalCents: Math.round(total * 100),
    };
    this.orders.set(orderId, order);
    const version = this.style === 'notification' ? 1 : this.writeVersion;
    const data = this.dataFor(order, version);
    if (poison) data.items = null;
    const event = makeEvent({
      id: this.ids.event(), type: 'OrderPlaced', version, key: orderId, correlationId: correlationId ?? `flow-${orderId}`,
      producer: 'order', orderVersion: 1, data,
    });
    try {
      this.producer.publish(event, { skipValidation: poison || (version >= 3 && this.breaking) });
    } catch (err) {
      this.orders.delete(orderId);
      throw err;
    }
    this.stats.placed++;
    const placed = { order, correlationId: event.correlationId };
    if (keyed) this.keys.remember(input, idempotencyKey, placed);
    return { ...placed, event, replayed: false };
  }

  /** The read API that thin events make others call: a method call here, an HTTP GET between services in production. */
  get(orderId) {
    this.stats.apiCalls++;
    if (this.readApiDown) {
      this.stats.apiFailures++;
      throw new TransientError('order read API unavailable');
    }
    const o = this.orders.get(orderId);
    if (!o) throw new Error(`unknown order ${orderId}`);
    return { ...o };
  }

  /** The event or command this service reacts to. */
  acts(event) {
    return this.flow === 'choreography' ? event.type === 'PaymentFailed' : event.type === 'CancelOrder';
  }

  /** Compensation: a failed payment cancels the order. */
  handle(event) {
    if (!this.acts(event)) return;
    if (this.cancelled.has(event.key)) {
      duplicate(this, event.key);
      return;
    }
    this.stats.handled++;
    const d = this.style === 'notification' ? null : this.reader.read(event);
    this.cancelled.add(event.key);
    // A command says why; PaymentFailed carries the payment's reason, which is not the order's.
    const reason = event.type === 'CancelOrder' ? d.reason : 'payment_failed';
    const data = this.style === 'notification' ? { orderId: event.key } : { orderId: event.key, reason, customerId: d.customerId };
    send(this, event.key, [causedBy(event, { id: this.ids.event(), type: 'OrderCancelled', data, producer: 'order' })]);
  }
}

/** Charges each order once. */
export class PaymentService {
  constructor(o) {
    Object.assign(this, base(o));
    this.failPermille = o.failPermille ?? 20;
    this.payments = new Map();
    this.stats.authorized = 0;
    this.stats.declined = 0;
  }

  acts(event) {
    return event.type === (this.flow === 'choreography' ? 'OrderPlaced' : 'AuthorizePayment');
  }

  /** Callbacks this event costs in the notification style. */
  callbacks(event) {
    return this.flow === 'choreography' && this.acts(event) ? 1 : 0;
  }

  handle(event) {
    if (!this.acts(event)) return;
    // Idempotent consumer: one payment per order, whatever is delivered twice.
    if (this.payments.has(event.key)) {
      duplicate(this, event.key);
      return;
    }
    const d = this.flow === 'orchestration' ? this.reader.read(event) : details(this, event);
    this.stats.handled++;
    const declined = hashKey(`pay:${event.key}`) % 1000 < this.failPermille;
    this.payments.set(event.key, { amount: d.total, currency: d.currency, declined });
    let out;
    if (declined) {
      this.stats.declined++;
      out = { type: 'PaymentFailed', data: this.style === 'notification' ? { orderId: event.key } : { orderId: event.key, reason: 'card_declined', customerId: d.customerId } };
    } else {
      this.stats.authorized++;
      out = {
        type: 'PaymentAuthorized',
        data: this.style === 'notification' ? { orderId: event.key } : { orderId: event.key, paymentId: `pay-${event.key}`, amount: d.total, currency: d.currency ?? 'EUR', customerId: d.customerId },
      };
    }
    send(this, event.key, [causedBy(event, { id: this.ids.event(), ...out, producer: 'payment' })]);
  }
}

/**
 * The kitchen. In the state style it keeps a local copy of each order's
 * items from OrderPlaced (a local read model), so it never calls the
 * order service. OrderPlaced and PaymentAuthorized come from two topics,
 * with no order between them: if the payment arrives first, the kitchen
 * parks it until the order's copy arrives.
 */
export class KitchenService {
  constructor(o) {
    Object.assign(this, base(o));
    this.local = new Map();
    this.parked = new Map();
    this.accepted = new Set();
    this.stats.parked = 0;
  }

  trigger() {
    return this.flow === 'choreography' ? 'PaymentAuthorized' : 'PrepareFood';
  }

  acts(event) {
    return event.type === this.trigger() || (event.type === 'OrderPlaced' && this.flow === 'choreography' && this.style === 'state');
  }

  callbacks(event) {
    return this.flow === 'choreography' && event.type === 'PaymentAuthorized' ? 1 : 0;
  }

  handle(event) {
    if (event.type === 'OrderPlaced' && this.flow === 'choreography' && this.style === 'state') {
      if (this.accepted.has(event.key) || this.local.has(event.key)) {
        duplicate(this, event.key);
        return;
      }
      const d = this.reader.read(event);
      const info = { restaurantId: d.restaurantId, city: d.city, customerId: d.customerId, items: d.items };
      const parked = this.parked.get(event.key);
      if (parked) {
        this.parked.delete(event.key);
        this.#cook(parked, info);
      } else this.local.set(event.key, info);
      return;
    }
    if (event.type !== this.trigger()) return;
    if (this.accepted.has(event.key) || this.parked.has(event.key)) {
      duplicate(this, event.key);
      return;
    }
    let info;
    if (this.flow === 'orchestration') info = this.reader.read(event);
    else if (this.style === 'notification') info = details(this, event);
    else {
      info = this.local.get(event.key);
      if (!info) {
        this.parked.set(event.key, event);
        this.stats.parked++;
        return;
      }
    }
    this.#cook(event, info);
  }

  #cook(cause, info) {
    this.stats.handled++;
    this.accepted.add(cause.key);
    this.local.delete(cause.key);
    const thin = this.style === 'notification';
    const accepted = causedBy(cause, {
      id: this.ids.event(), type: 'OrderAccepted', producer: 'kitchen',
      data: thin ? { orderId: cause.key } : { orderId: cause.key, restaurantId: info.restaurantId, etaMin: 10 + (hashKey(cause.key) % 20) },
    });
    const ready = causedBy(accepted, {
      id: this.ids.event(), type: 'FoodReady', producer: 'kitchen',
      data: thin ? { orderId: cause.key } : { orderId: cause.key, restaurantId: info.restaurantId, city: info.city, customerId: info.customerId },
    });
    send(this, cause.key, [accepted, ready]);
  }
}

/** Assigns a courier and delivers. */
export class DispatchService {
  constructor(o) {
    Object.assign(this, base(o));
    this.assigned = new Set();
  }

  acts(event) {
    return event.type === (this.flow === 'choreography' ? 'FoodReady' : 'AssignCourier');
  }

  callbacks(event) {
    return this.flow === 'choreography' && this.acts(event) ? 1 : 0;
  }

  handle(event) {
    if (!this.acts(event)) return;
    if (this.assigned.has(event.key)) {
      duplicate(this, event.key);
      return;
    }
    const d = this.flow === 'orchestration' ? this.reader.read(event) : details(this, event);
    this.stats.handled++;
    this.assigned.add(event.key);
    const courierId = `courier-${hashKey(`${d.city}:${event.key}`) % 400}`;
    const thin = this.style === 'notification';
    const assigned = causedBy(event, {
      id: this.ids.event(), type: 'CourierAssigned', producer: 'dispatch',
      data: thin ? { orderId: event.key } : { orderId: event.key, courierId, customerId: d.customerId },
    });
    const delivered = causedBy(assigned, {
      id: this.ids.event(), type: 'OrderDelivered', producer: 'dispatch',
      data: thin ? { orderId: event.key } : { orderId: event.key, courierId, customerId: d.customerId },
    });
    send(this, event.key, [assigned, delivered]);
  }
}

/** Pushes to customers; remembers (order, event type), so a repeated event is not pushed twice even under a new id. */
export class NotificationService {
  static TRIGGERS = new Set(['CourierAssigned', 'OrderDelivered', 'OrderCancelled']);

  constructor(o) {
    Object.assign(this, base(o));
    this.sent = new Set();
    this.stats.pushes = 0;
    this.last = [];
  }

  acts(event) {
    return NotificationService.TRIGGERS.has(event.type);
  }

  callbacks(event) {
    return this.acts(event) ? 1 : 0;
  }

  handle(event) {
    if (!this.acts(event)) return;
    const push = `${event.key}:${event.type}`;
    if (this.sent.has(push)) {
      this.stats.duplicates++;
      return;
    }
    const d = details(this, event);
    this.stats.handled++;
    this.sent.add(push);
    this.stats.pushes++;
    if (this.last.length < 5) this.last.push({ to: d.customerId, orderId: event.key, about: event.type });
  }
}

/**
 * Orchestration: one service owns the flow. It listens to the results and
 * sends the next command, so the flow is written in one place (and the
 * other services no longer know about each other), at the cost of more
 * messages and one more hop per step.
 */
export class Orchestrator {
  static NEXT = { OrderPlaced: 'AuthorizePayment', PaymentAuthorized: 'PrepareFood', PaymentFailed: 'CancelOrder', FoodReady: 'AssignCourier' };

  constructor(o) {
    Object.assign(this, base(o));
    this.flows = new Map();
    this.stats.commands = 0;
    this.stats.completed = 0;
  }

  acts(event) {
    return event.type in Orchestrator.NEXT || event.type === 'OrderDelivered' || event.type === 'OrderCancelled';
  }

  handle(event) {
    if (!this.acts(event)) return;
    let f = this.flows.get(event.key);
    if (event.type === 'OrderPlaced') {
      if (f) {
        duplicate(this, `${event.key}:${event.type}`);
        return;
      }
      const d = this.reader.read(event);
      this.flows.set(event.key, (f = { step: 'placed', done: new Set(), order: d }));
    }
    if (!f || f.done.has(event.type)) {
      duplicate(this, `${event.key}:${event.type}`);
      return;
    }
    f.done.add(event.type);
    this.stats.handled++;
    if (event.type === 'OrderDelivered' || event.type === 'OrderCancelled') {
      f.step = event.type === 'OrderDelivered' ? 'delivered' : 'cancelled';
      f.order = null;
      this.stats.completed++;
      return;
    }
    const o = f.order;
    const type = Orchestrator.NEXT[event.type];
    const data = {
      AuthorizePayment: { orderId: event.key, total: o.total, currency: o.currency, customerId: o.customerId },
      PrepareFood: { orderId: event.key, restaurantId: o.restaurantId, items: o.items, city: o.city, customerId: o.customerId },
      AssignCourier: { orderId: event.key, restaurantId: o.restaurantId, city: o.city, customerId: o.customerId },
      CancelOrder: { orderId: event.key, reason: 'payment_failed', customerId: o.customerId },
    }[type];
    f.step = type;
    this.stats.commands++;
    // A command keeps the order version of its cause: the service it goes to moves the order on.
    send(this, `${event.key}:${event.type}`, [causedBy(event, { id: this.ids.event(), type, data, producer: 'orchestrator', step: 0 })]);
  }
}
