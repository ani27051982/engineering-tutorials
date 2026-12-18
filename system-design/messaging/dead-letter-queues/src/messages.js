/**
 * The order events and their schema.
 *
 * Every order produces three events with the order id as key, so they
 * share a partition and keep their order: `OrderCreated` (seq 1, with the
 * items), `OrderPaid` (seq 2) and `OrderShipped` (seq 3). Applying them out
 * of order is a business bug (shipping an order the warehouse has not seen,
 * or a late `OrderCreated` moving a shipped order back to CREATED), which
 * is why a retry design has to care about per-key order.
 *
 * Headers travel with a message through every retry tier, the DLQ and a
 * redrive: `message-id` and `idempotency-key` (stable for the life of the
 * message), `x-request-id` (the POST that produced it), `published-at`,
 * `schema`, and later `attempts` (one entry per failed attempt),
 * `first-failure-at`, `not-before` (retry tiers) and `redrive-of`.
 * @module messages
 *
 * Author: Animesh Kumar Dubey
 */

export const EVENT_TYPES = Object.freeze(['OrderCreated', 'OrderPaid', 'OrderShipped']);
export const STATUS_OF = Object.freeze({ OrderCreated: 'CREATED', OrderPaid: 'PAID', OrderShipped: 'SHIPPED' });
export const WAREHOUSES = Object.freeze(['w-0', 'w-1', 'w-2', 'w-3', 'w-4', 'w-5', 'w-6', 'w-7']);
export const SCHEMA = 'order-event/v2';

const ORDER_ID = /^ord-[0-9a-z]{1,16}$/;

/**
 * Checks an order event against `order-event/v2`.
 * @param {unknown} e
 * @returns {string[]} problems (empty when valid)
 */
export function validateOrderEvent(e) {
  if (e === null || typeof e !== 'object' || Array.isArray(e)) return ['body must be an object'];
  const p = [];
  if (typeof e.orderId !== 'string' || !ORDER_ID.test(e.orderId)) p.push('orderId: must look like ord-1a2b');
  if (!EVENT_TYPES.includes(e.type)) p.push(`type: one of ${EVENT_TYPES.join(', ')}`);
  if (!Number.isInteger(e.seq) || e.seq < 1 || e.seq > 3) p.push('seq: integer 1 to 3');
  else if (EVENT_TYPES.includes(e.type) && EVENT_TYPES.indexOf(e.type) + 1 !== e.seq) p.push('seq: does not match type');
  if (!WAREHOUSES.includes(e.warehouse)) p.push('warehouse: one of w-0 to w-7');
  if (e.type === 'OrderCreated') {
    if (!Array.isArray(e.items) || e.items.length === 0 || e.items.length > 50) p.push('items: 1 to 50 items');
    else {
      e.items.forEach((it, i) => {
        if (!it || typeof it.sku !== 'string' || it.sku.length === 0 || it.sku.length > 32) p.push(`items[${i}].sku: required string`);
        if (!Number.isInteger(it?.quantity) || it.quantity < 1 || it.quantity > 1000) p.push(`items[${i}].quantity: required integer 1 to 1000`);
      });
    }
  }
  return p;
}

/**
 * Named fixes for fix-and-replay. A redrive applies one by name; there is
 * no way to send code to the service. Each returns a new payload.
 */
export const FIXES = Object.freeze({
  /** A producer release sent `qty` instead of `quantity`. */
  'rename-qty-to-quantity': (e) => ({
    ...e,
    items: Array.isArray(e?.items) ? e.items.map((it) => {
      if (!it || typeof it !== 'object' || it.quantity !== undefined || it.qty === undefined) return it;
      const { qty, ...rest } = it;
      return { ...rest, quantity: typeof qty === 'string' && /^\d+$/.test(qty) ? Number(qty) : qty };
    }) : e?.items,
  }),
  /** A producer forgot the warehouse; the default one ships it. */
  'default-warehouse': (e) => (e && typeof e === 'object' && e.warehouse === undefined ? { ...e, warehouse: 'w-0' } : e),
});

/**
 * The events of one order.
 * @param {string} orderId
 * @param {{warehouse?: string, items?: object[]}} [o]
 * @returns {object[]} seq 1..3
 */
export function orderEvents(orderId, { warehouse = 'w-0', items = [{ sku: 'sku-1', quantity: 1 }] } = {}) {
  return [
    { orderId, type: 'OrderCreated', seq: 1, warehouse, items },
    { orderId, type: 'OrderPaid', seq: 2, warehouse, amountCents: 1999 },
    { orderId, type: 'OrderShipped', seq: 3, warehouse },
  ];
}
