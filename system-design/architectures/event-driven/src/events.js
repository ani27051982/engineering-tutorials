/**
 * The events of the order flow and their envelope.
 *
 * Every event carries, besides its data:
 *
 * - `id`: unique per event; effects name it as their `causationId` (consumers
 *   dedupe by order and step instead, because a repeated event may get a new id);
 * - `type` and `version`: the schema it was written with;
 * - `key`: the partition key (the order id: all of one order's events go to
 *   one partition of each topic);
 * - `correlationId`: the business flow (one per order), copied from cause
 *   to effect, so one search finds the whole flow;
 * - `causationId`: the id of the event (or command) that caused this one,
 *   so the flow can be drawn as a tree;
 * - `orderVersion`: the step of the order this event moves it to (1 placed,
 *   2 paid, ... 6 delivered). Producers set it from their cause, consumers
 *   apply events in this order and use it to drop duplicates and to park an
 *   event that arrived before the one it follows.
 * @module events
 *
 * @author Animesh Kumar Dubey
 */

/** The happy path, in order. */
export const FLOW = ['OrderPlaced', 'PaymentAuthorized', 'OrderAccepted', 'FoodReady', 'CourierAssigned', 'OrderDelivered'];

/** The order version each event type moves an order to. */
export const STEP = Object.freeze({
  OrderPlaced: 1, PaymentAuthorized: 2, PaymentFailed: 2, OrderAccepted: 3, OrderCancelled: 3,
  FoodReady: 4, CourierAssigned: 5, OrderDelivered: 6,
});

/** The status an order shows after each event. */
export const STATUS = Object.freeze({
  OrderPlaced: 'PLACED', PaymentAuthorized: 'PAID', PaymentFailed: 'PAYMENT_FAILED', OrderAccepted: 'ACCEPTED',
  OrderCancelled: 'CANCELLED', FoodReady: 'READY', CourierAssigned: 'COURIER_ASSIGNED', OrderDelivered: 'DELIVERED',
});

/** Statuses after which nothing else happens. */
export const TERMINAL = new Set(['DELIVERED', 'CANCELLED']);

/** Domain event topics (one per producing service). */
export const EVENT_TOPICS = ['orders', 'payments', 'kitchen', 'dispatch'];

/** Command topics, used only by orchestration (one per receiving service). */
export const COMMAND_TOPICS = ['payment.commands', 'kitchen.commands', 'dispatch.commands', 'order.commands'];

/** Where each event or command type is published. */
export const TOPIC_OF = Object.freeze({
  OrderPlaced: 'orders', OrderCancelled: 'orders',
  PaymentAuthorized: 'payments', PaymentFailed: 'payments',
  OrderAccepted: 'kitchen', FoodReady: 'kitchen',
  CourierAssigned: 'dispatch', OrderDelivered: 'dispatch',
  AuthorizePayment: 'payment.commands', PrepareFood: 'kitchen.commands', AssignCourier: 'dispatch.commands', CancelOrder: 'order.commands',
});

/** Commands are messages too, but they are requests to one service, not facts. */
export const COMMANDS = new Set(['AuthorizePayment', 'PrepareFood', 'AssignCourier', 'CancelOrder']);

/** Cities, their currency and their share of orders. */
export const CITIES = [
  { city: 'Berlin', currency: 'EUR', share: 0.35 },
  { city: 'London', currency: 'GBP', share: 0.3 },
  { city: 'Paris', currency: 'EUR', share: 0.2 },
  { city: 'Madrid', currency: 'EUR', share: 0.15 },
];
export const CURRENCY_OF = Object.freeze(Object.fromEntries(CITIES.map((c) => [c.city, c.currency])));

/**
 * Deterministic ids, `evt-00001b` style (base 36): the same run gives the
 * same ids, so golden files and logs are stable.
 * @param {string} prefix
 * @returns {() => string}
 */
export function idGenerator(prefix) {
  let n = 0;
  return () => `${prefix}-${(++n).toString(36).padStart(6, '0')}`;
}

/**
 * Builds an event envelope.
 * @param {object} o
 * @returns {{id: string, type: string, version: number, key: string, correlationId: string, causationId: string|null, producer: string, orderVersion: number, data: object}}
 */
export function makeEvent({ id, type, version = 1, key, data, correlationId, causationId = null, producer, orderVersion }) {
  return { id, type, version, key, correlationId, causationId, producer, orderVersion, data };
}

/**
 * An event caused by another: same key and correlation id, causation id
 * set to the cause, order version from the cause plus `step`.
 */
export function causedBy(cause, { id, type, version = 1, data, producer, step = 1 }) {
  return makeEvent({
    id, type, version, key: cause.key, data, correlationId: cause.correlationId, causationId: cause.id, producer,
    orderVersion: cause.orderVersion + step,
  });
}

/** Size of an event on the wire (JSON). @param {object} e @returns {number} */
export const eventBytes = (e) => Buffer.byteLength(JSON.stringify(e));

/** Money in the order's currency, rounded to cents. */
export const round2 = (x) => Math.round(x * 100) / 100;
