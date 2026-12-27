/**
 * Facade pattern: one simple `placeOrder` call in front of three subsystems
 * (inventory, payment, shipping) that each have their own API and failure
 * modes.
 *
 * The facade does not add new behaviour; it owns the *sequence* and the
 * clean-up when a later step fails, so callers cannot get it wrong.
 * The subsystems stay public: advanced callers (or the saga lesson) may
 * still use them directly.
 *
 * @module structural/facade/order-facade
 *
 * @author Animesh Kumar Dubey
 */

/** Thrown when stock is missing for a SKU. */
export class OutOfStockError extends Error {
  /**
   * @param {string} sku
   * @param {number} requested
   * @param {number} available
   */
  constructor(sku, requested, available) {
    super(`out of stock: ${sku} (requested ${requested}, available ${available})`);
    this.name = 'OutOfStockError';
  }
}

/** Thrown when the payment provider declines a charge. */
export class PaymentDeclinedError extends Error {
  /** @param {string} customerId */
  constructor(customerId) {
    super(`payment declined for customer ${customerId}`);
    this.name = 'PaymentDeclinedError';
  }
}

/** Thrown by the facade when an order could not be placed; `cause` holds the subsystem error. */
export class OrderFailedError extends Error {
  /**
   * @param {string} message
   * @param {Error} cause
   */
  constructor(message, cause) {
    super(message, { cause });
    this.name = 'OrderFailedError';
  }
}

/** Subsystem 1: stock levels per SKU. */
export class Inventory {
  /** @type {Map<string, number>} */
  #stock;

  /** @param {Record<string, number>} initialStock SKU -> units on hand */
  constructor(initialStock = {}) {
    this.#stock = new Map(Object.entries(initialStock));
  }

  /**
   * @param {string} sku
   * @returns {number} units on hand (0 for unknown SKUs)
   */
  available(sku) {
    return this.#stock.get(sku) ?? 0;
  }

  /**
   * Takes units out of stock.
   * @param {string} sku
   * @param {number} quantity positive integer
   * @throws {OutOfStockError}
   */
  reserve(sku, quantity) {
    assertPositiveInteger(quantity, 'quantity');
    const have = this.available(sku);
    if (have < quantity) {
      throw new OutOfStockError(sku, quantity, have);
    }
    this.#stock.set(sku, have - quantity);
  }

  /**
   * Puts units back (compensation for `reserve`).
   * @param {string} sku
   * @param {number} quantity positive integer
   */
  release(sku, quantity) {
    assertPositiveInteger(quantity, 'quantity');
    this.#stock.set(sku, this.available(sku) + quantity);
  }
}

/** Subsystem 2: charges and refunds. */
export class PaymentService {
  /** @type {Set<string>} */
  #declined;
  /** @type {Map<string, {customerId: string, amountCents: number, refunded: boolean}>} */
  #payments = new Map();
  #nextId = 1;

  /** @param {{declinedCustomers?: string[]}} [options] customers whose cards are declined */
  constructor({ declinedCustomers = [] } = {}) {
    this.#declined = new Set(declinedCustomers);
  }

  /**
   * @param {string} customerId
   * @param {number} amountCents non-negative integer
   * @returns {string} payment id such as "pay-1"
   * @throws {PaymentDeclinedError}
   */
  charge(customerId, amountCents) {
    // Safe, not just integer: above 2^53 a number skips single cents.
    if (!Number.isSafeInteger(amountCents) || amountCents < 0) {
      throw new RangeError(`amountCents must be a non-negative safe integer, got ${amountCents}`);
    }
    if (this.#declined.has(customerId)) {
      throw new PaymentDeclinedError(customerId);
    }
    const id = `pay-${this.#nextId++}`;
    this.#payments.set(id, { customerId, amountCents, refunded: false });
    return id;
  }

  /**
   * Refunds a payment (compensation for `charge`). Refunding twice is a no-op
   * so compensations can be retried safely.
   * @param {string} paymentId
   * @throws {RangeError} for an unknown payment id
   */
  refund(paymentId) {
    const payment = this.#payments.get(paymentId);
    if (!payment) {
      throw new RangeError(`unknown payment: ${paymentId}`);
    }
    payment.refunded = true;
  }

  /**
   * @param {string} paymentId
   * @returns {{customerId: string, amountCents: number, refunded: boolean} | undefined} a copy
   */
  lookup(paymentId) {
    const p = this.#payments.get(paymentId);
    return p ? { ...p } : undefined;
  }
}

/** Subsystem 3: creates shipments. */
export class ShippingService {
  #nextId = 1;
  /** @type {Array<{trackingId: string, address: string, sku: string, quantity: number}>} */
  shipments = [];

  /**
   * @param {string} address
   * @param {string} sku
   * @param {number} quantity
   * @returns {string} tracking id such as "trk-1"
   * @throws {TypeError} when the address is empty
   */
  ship(address, sku, quantity) {
    if (typeof address !== 'string' || address.trim() === '') {
      throw new TypeError('shipping address is required');
    }
    const trackingId = `trk-${this.#nextId++}`;
    this.shipments.push({ trackingId, address, sku, quantity });
    return trackingId;
  }
}

/**
 * @typedef {object} OrderRequest
 * @property {string} customerId
 * @property {string} sku
 * @property {number} quantity
 * @property {number} unitPriceCents
 * @property {string} address
 */

/**
 * @typedef {object} OrderReceipt
 * @property {string} orderId
 * @property {number} totalCents
 * @property {string} paymentId
 * @property {string} trackingId
 */

/** The facade. */
export class OrderFacade {
  #nextOrder = 1;

  /**
   * @param {Inventory} inventory
   * @param {PaymentService} payment
   * @param {ShippingService} shipping
   */
  constructor(inventory, payment, shipping) {
    this.inventory = inventory;
    this.payment = payment;
    this.shipping = shipping;
  }

  /**
   * Reserve stock, charge, ship. If a later step fails, earlier steps are
   * undone (stock released, payment refunded) before the error is thrown,
   * so an order is not left "charged but not shipped". If the refund fails as
   * well, the cause is an `AggregateError` with both errors: somebody has to
   * repeat that refund.
   * @param {OrderRequest} request
   * @returns {OrderReceipt}
   * @throws {OrderFailedError} with the subsystem error as `cause`
   */
  placeOrder({ customerId, sku, quantity, unitPriceCents, address }) {
    try {
      this.inventory.reserve(sku, quantity);
    } catch (err) {
      throw new OrderFailedError(`could not reserve ${sku}`, err);
    }

    const totalCents = unitPriceCents * quantity;
    let paymentId;
    try {
      paymentId = this.payment.charge(customerId, totalCents);
    } catch (err) {
      this.inventory.release(sku, quantity);
      throw new OrderFailedError(`payment failed for ${customerId}`, err);
    }

    let trackingId;
    try {
      trackingId = this.shipping.ship(address, sku, quantity);
    } catch (err) {
      // Undo in reverse order of the steps that succeeded. A refund can fail
      // too; the stock must come back even then.
      let cause = err;
      try {
        this.payment.refund(paymentId);
      } catch (refundError) {
        cause = new AggregateError([err, refundError], 'shipping failed, and the refund after it too');
      }
      this.inventory.release(sku, quantity);
      throw new OrderFailedError('shipping failed', cause);
    }

    return { orderId: `ord-${this.#nextOrder++}`, totalCents, paymentId, trackingId };
  }
}

/**
 * @param {unknown} value
 * @param {string} name
 */
function assertPositiveInteger(value, name) {
  if (!Number.isInteger(value) || value <= 0) {
    throw new RangeError(`${name} must be a positive integer, got ${value}`);
  }
}

/**
 * Runnable demo: one `placeOrder` call drives inventory, payment and
 * shipping. Then three failing orders show how the facade cleans up: out of
 * stock (nothing to undo), a declined card (stock released) and a missing
 * address (payment refunded and stock released). Stock levels are printed
 * after each order so the rollbacks are visible.
 *
 * Run from `designpatterns/nodejs`:
 *
 *     node structural/facade/order-facade.js
 *
 * Importing this module (tests, other lessons) does not run it.
 */
function main() {
  console.log('== Facade: OrderFacade over inventory, payment and shipping ==');
  const inventory = new Inventory({ A1: 5 });
  const payment = new PaymentService({ declinedCustomers: ['bad-card'] });
  const shipping = new ShippingService();
  const facade = new OrderFacade(inventory, payment, shipping);
  const order = { customerId: 'c1', sku: 'A1', quantity: 2, unitPriceCents: 1250, address: '1 Main St' };
  const receipt = facade.placeOrder(order);
  console.log(`placeOrder(2 x A1 @ 1250) -> ${JSON.stringify(receipt)}; stock A1 -> ${inventory.available('A1')}`);
  const failures = [
    ['10 x A1 (out of stock)', { ...order, quantity: 10 }],
    ['customer bad-card', { ...order, customerId: 'bad-card' }],
    ['empty address', { ...order, address: ' ' }],
  ];
  for (const [label, attempt] of failures) {
    try {
      facade.placeOrder(attempt);
    } catch (err) {
      // The facade hides which subsystem failed but keeps it in `cause`.
      console.log(
        `placeOrder(${label}) -> error: ${err.name}: ${err.message} (cause ${err.cause.name}); stock A1 -> ${inventory.available('A1')}`,
      );
    }
  }
  // The shipping failure charged pay-2 and then refunded it (the declined card never got an id).
  console.log(`payment.lookup('pay-2') -> ${JSON.stringify(payment.lookup('pay-2'))}`);
  console.log(`shipments -> ${shipping.shipments.length}`);
}

if (process.argv[1] === import.meta.filename) main();
