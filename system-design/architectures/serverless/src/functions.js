/**
 * The functions of the lesson's shop, deployed on the platform:
 *
 *   get-product     GET /api/products/{id}: one read from the database
 *   create-order    POST /api/orders: validates, stores, queues the payment
 *   charge          consumes the payments queue (batches) or runs as a workflow step: charges a card
 *   validate-order  checkout workflow: prices the items
 *   reserve-stock   checkout workflow, fan-out: one call per item
 *   refund          checkout workflow, compensation: pays back what the checkout charged, once
 *   release-stock   checkout workflow, compensation
 *   notify          checkout workflow: tells the customer
 *   report          POST /api/reports (asynchronous): a heavy batch job
 *
 * Each has a handler (real logic on in-memory services) and a model of its
 * cost (`initMs` for a cold start, `model` for CPU ms at one vCPU, I/O ms
 * and memory per invocation). Two profiles: `sim` has realistic
 * durations (a 180 to 340 ms init, a card network that takes 250 ms or
 * more) for the virtual clock; `real` has short ones so the HTTP service
 * and its tests run in milliseconds.
 * @module functions
 *
 * @author Animesh Kumar Dubey
 */

import { expSample } from './clock.js';
import { chargeBatchHandler, chargeHandler, IdempotencyStore, PaymentProvider, refundOne } from './idempotency.js';

/** Durations of each profile, in ms. */
export const PROFILES = Object.freeze({
  sim: {
    idleTimeoutMs: 300_000, initBaseMs: 180, initJitterMs: 160, readCpuMs: 6, readCpuTailMs: 3, readIoMs: 10, readIoTailMs: 8,
    writeCpuMs: 8, writeIoMs: 15, cardMs: 250, cardTailMs: 100, smallMs: 15, reportCpuMs: 400, reportIoMs: 1500,
  },
  real: {
    idleTimeoutMs: 60_000, initBaseMs: 15, initJitterMs: 10, readCpuMs: 0.3, readCpuTailMs: 0.2, readIoMs: 1, readIoTailMs: 1,
    writeCpuMs: 0.3, writeIoMs: 1.5, cardMs: 5, cardTailMs: 2, smallMs: 1, reportCpuMs: 5, reportIoMs: 20,
  },
});

/** A product id the catalogue knows. */
export const productId = (n) => `p-${String(n).padStart(4, '0')}`;

/** Thrown when an item cannot be reserved (not worth retrying). */
export class OutOfStock extends Error {
  constructor(sku) {
    super(`not enough stock for ${sku}`);
    this.name = 'OutOfStock';
  }
}

/**
 * The shop's in-memory services: catalogue, orders, stock, the payment
 * provider and the idempotency store. Handlers reach them as `ctx.services`.
 * @param {{clock: object, products?: number, chargeMode?: string, leaseMs?: number, replicaLagMs?: number}} o
 */
export function createServices({ clock, products = 500, chargeMode = 'store+key', leaseMs = 10_000, replicaLagMs = 0 }) {
  const catalogue = new Map();
  const stock = new Map();
  for (let i = 1; i <= products; i++) {
    catalogue.set(productId(i), { id: productId(i), name: `Product ${i}`, priceCents: 500 + ((i * 37) % 4500) });
    stock.set(productId(i), 1000);
  }
  stock.set('sold-out', 0);
  catalogue.set('sold-out', { id: 'sold-out', name: 'Sold out item', priceCents: 999 });
  return {
    catalogue, stock, orders: new Map(), reservations: new Map(), notifications: [], reports: 0,
    provider: new PaymentProvider(), store: new IdempotencyStore({ clock, leaseMs, replicaLagMs }), chargeMode, queues: {},
  };
}

/** Prices a list of items; throws on an unknown product. */
function price(services, items) {
  let total = 0;
  for (const it of items) {
    const p = services.catalogue.get(it.sku);
    if (!p) throw Object.assign(new Error(`unknown product ${it.sku}`), { name: 'ValidationError' });
    total += p.priceCents * it.qty;
  }
  return total;
}

/** @returns {string[]} problems with an order body */
export function validateOrder(body) {
  const problems = [];
  if (!body || typeof body !== 'object') return ['body must be a JSON object'];
  if (typeof body.orderId !== 'string' || !/^[A-Za-z0-9-]{4,40}$/.test(body.orderId)) problems.push('orderId: 4 to 40 letters, digits or dashes (the client makes it, so a retry reuses it)');
  if (typeof body.customerId !== 'string' || body.customerId.length === 0 || body.customerId.length > 40) problems.push('customerId: a string');
  if (!Array.isArray(body.items) || body.items.length === 0 || body.items.length > 25) problems.push('items: 1 to 25 items');
  else body.items.forEach((it, i) => {
    if (!it || typeof it.sku !== 'string' || !Number.isInteger(it.qty) || it.qty < 1 || it.qty > 100) problems.push(`items[${i}]: {sku, qty 1..100}`);
  });
  return problems;
}

/**
 * The function definitions for a profile.
 * @param {{profile?: 'sim'|'real', services: object}} o
 * @returns {object[]}
 */
export function functionDefs({ profile = 'sim', services }) {
  const P = PROFILES[profile];
  const init = (extra = 0) => (rand) => P.initBaseMs + extra + rand() * P.initJitterMs;
  const chargeDeps = { store: services.store, provider: services.provider, mode: services.chargeMode };
  const batch = chargeBatchHandler(chargeDeps);
  const single = chargeHandler(chargeDeps);
  return [
    {
      name: 'get-product', memoryMb: 512, timeoutMs: 3000, idleTimeoutMs: P.idleTimeoutMs, usesDb: true, initMs: init(),
      model: (_e, rand) => ({ cpuMs: P.readCpuMs + expSample(rand, P.readCpuTailMs), ioMs: P.readIoMs + expSample(rand, P.readIoTailMs), memMb: 30 }),
      handler: (event, { services: s }) => {
        const p = s.catalogue.get(event.productId);
        return p ? { statusCode: 200, body: { ...p, stock: s.stock.get(p.id) } } : { statusCode: 404, body: { error: 'no such product' } };
      },
    },
    {
      name: 'create-order', memoryMb: 512, timeoutMs: 3000, idleTimeoutMs: P.idleTimeoutMs, usesDb: true, initMs: init(),
      model: (_e, rand) => ({ cpuMs: P.writeCpuMs, ioMs: P.writeIoMs + expSample(rand, P.writeIoMs / 2), memMb: 40 }),
      handler: (body, { services: s, requestId }) => {
        const problems = validateOrder(body);
        if (problems.length) return { statusCode: 400, body: { error: 'invalid order', problems } };
        let amountCents;
        try {
          amountCents = price(s, body.items);
        } catch (err) {
          return { statusCode: 400, body: { error: err.message } };
        }
        // The client's orderId makes the write idempotent: a retried POST finds the same order.
        const existing = s.orders.get(body.orderId);
        if (!existing) s.orders.set(body.orderId, { orderId: body.orderId, customerId: body.customerId, items: body.items, amountCents, requestId });
        // The payment message is sent again on a retry: the charge consumer is what must be idempotent.
        s.queues.payments?.send(body.orderId, { orderId: body.orderId, amountCents });
        return { statusCode: existing ? 200 : 201, body: { orderId: body.orderId, amountCents, status: 'PAYMENT_PENDING', replayed: Boolean(existing) } };
      },
    },
    {
      name: 'charge', memoryMb: 256, timeoutMs: 6000, idleTimeoutMs: P.idleTimeoutMs, initMs: init(40),
      model: (event, rand) => {
        const n = event.Records?.length ?? 1;
        return { cpuMs: 1 + 0.5 * n, ioMs: P.cardMs + expSample(rand, P.cardTailMs), memMb: 20 + 2 * n };
      },
      handler: (event, ctx) => (event.Records ? batch(event, ctx) : single({ orderId: event.orderId, amountCents: event.amountCents, checkoutId: event.executionId ?? null }, ctx)),
    },
    {
      name: 'refund', memoryMb: 256, timeoutMs: 6000, idleTimeoutMs: P.idleTimeoutMs, initMs: init(40),
      model: (_e, rand) => ({ cpuMs: 1.5, ioMs: P.cardMs + expSample(rand, P.cardTailMs), memMb: 20 }),
      handler: (event, ctx) => refundOne({ orderId: event.orderId, checkoutId: event.executionId ?? null }, ctx, chargeDeps),
    },
    {
      name: 'validate-order', memoryMb: 256, timeoutMs: 3000, idleTimeoutMs: P.idleTimeoutMs, initMs: init(),
      model: () => ({ cpuMs: 2, ioMs: P.smallMs, memMb: 10 }),
      handler: (event, { services: s }) => {
        const problems = validateOrder(event);
        if (problems.length) throw Object.assign(new Error(problems.join('; ')), { name: 'ValidationError' });
        return price(s, event.items);
      },
    },
    {
      name: 'reserve-stock', memoryMb: 256, timeoutMs: 3000, idleTimeoutMs: P.idleTimeoutMs, initMs: init(),
      model: (_e, rand) => ({ cpuMs: 1, ioMs: P.smallMs + expSample(rand, P.smallMs), memMb: 10 }),
      handler: ({ item, orderId }, { services: s }) => {
        const key = `${orderId}:${item.sku}`;
        if (s.reservations.has(key)) return s.reservations.get(key); // a retried step reserves once
        const left = s.stock.get(item.sku) ?? 0;
        if (left < item.qty) throw new OutOfStock(item.sku);
        s.stock.set(item.sku, left - item.qty);
        const r = { sku: item.sku, qty: item.qty };
        s.reservations.set(key, r);
        return r;
      },
    },
    {
      name: 'release-stock', memoryMb: 256, timeoutMs: 3000, idleTimeoutMs: P.idleTimeoutMs, initMs: init(),
      model: () => ({ cpuMs: 1, ioMs: P.smallMs, memMb: 10 }),
      handler: ({ item, orderId }, { services: s }) => {
        const key = `${orderId}:${item.sku}`;
        const r = s.reservations.get(key);
        if (!r) return { released: 0 }; // never reserved, or already released: compensation is idempotent too
        s.reservations.delete(key);
        s.stock.set(item.sku, (s.stock.get(item.sku) ?? 0) + r.qty);
        return { released: r.qty };
      },
    },
    {
      name: 'notify', memoryMb: 256, timeoutMs: 3000, idleTimeoutMs: P.idleTimeoutMs, initMs: init(),
      model: () => ({ cpuMs: 1, ioMs: P.smallMs * 2, memMb: 10 }),
      handler: (event, { services: s }) => {
        s.notifications.push(event.orderId);
        return { sent: true };
      },
    },
    {
      name: 'report', memoryMb: 1024, timeoutMs: 15_000, idleTimeoutMs: P.idleTimeoutMs, initMs: init(100),
      model: (_e, rand) => ({ cpuMs: P.reportCpuMs, ioMs: P.reportIoMs + expSample(rand, P.reportIoMs / 3), memMb: 300 }),
      handler: (_e, { services: s }) => {
        s.reports++;
        return { rows: 10_000 };
      },
    },
  ];
}

/**
 * The checkout workflow: validate, reserve every item in parallel, charge,
 * notify. A failure undoes the steps before it, last one first: before the
 * charge there is only stock to release; from the charge on, the card is
 * refunded first. A charge step that failed may have charged all the same
 * (it timed out after the card network had answered), so it goes through the
 * refund too, which finds out. If even the refund fails for good, the stock
 * is still released and the execution ends in RefundOwed, which must page a
 * person: somebody is waiting for their money.
 */
export const CHECKOUT = Object.freeze({
  name: 'checkout',
  startAt: 'Validate',
  states: {
    Validate: { type: 'task', fn: 'validate-order', next: 'Reserve', resultKey: 'amountCents', retry: { maxAttempts: 3, intervalMs: 200, backoffRate: 2, retryOn: ['throttled', 'timeout'] } },
    Reserve: {
      type: 'map', itemsKey: 'items', fn: 'reserve-stock', maxConcurrency: 10, next: 'Charge', resultKey: 'reservations',
      retry: { maxAttempts: 3, intervalMs: 200, backoffRate: 2, retryOn: ['throttled', 'timeout'] }, catch: { next: 'Release' },
    },
    Charge: { type: 'task', fn: 'charge', next: 'Notify', resultKey: 'charge', retry: { maxAttempts: 3, intervalMs: 1000, backoffRate: 2 }, catch: { next: 'Refund' } },
    Notify: { type: 'task', fn: 'notify', end: true, retry: { maxAttempts: 3, intervalMs: 200, backoffRate: 2 }, catch: { next: 'Refund' } },
    Refund: { type: 'task', fn: 'refund', next: 'Release', resultKey: 'refund', retry: { maxAttempts: 5, intervalMs: 1000, backoffRate: 2 }, catch: { next: 'ReleaseUnrefunded' } },
    Release: { type: 'map', itemsKey: 'items', fn: 'release-stock', maxConcurrency: 10, next: 'Failed', retry: { maxAttempts: 5, intervalMs: 200, backoffRate: 2 } },
    Failed: { type: 'fail', error: 'checkout failed; reserved stock released' },
    ReleaseUnrefunded: { type: 'map', itemsKey: 'items', fn: 'release-stock', maxConcurrency: 10, next: 'RefundOwed', retry: { maxAttempts: 5, intervalMs: 200, backoffRate: 2 } },
    RefundOwed: { type: 'fail', error: 'checkout failed; reserved stock released, but the refund did not go through: pay it back by hand' },
  },
});

/** The same steps one at a time (what a chain of functions calling functions does). */
export const CHECKOUT_SEQUENTIAL = Object.freeze({
  ...CHECKOUT,
  name: 'checkout-sequential',
  states: Object.fromEntries(Object.entries(CHECKOUT.states).map(([name, s]) => [name, s.type === 'map' ? { ...s, maxConcurrency: 1 } : s])),
});
