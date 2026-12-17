/**
 * Database per Service: each service owns its data and hides it behind an API.
 *
 * The order service must know whether a customer can afford an order. With
 * one shared database it would simply read the customers table. Here it
 * cannot: the customer service keeps its rows in a private field, and the
 * only way in is its public API (`reserveCredit` / `releaseCredit` /
 * `availableCredit`).
 *
 * Why bother? Whoever reads a table depends on its schema and has to copy the
 * rules that keep it consistent. {@link SharedDatabaseOrderService} at the
 * bottom shows such a copied rule going wrong.
 *
 * Both services run in one process here; in production each would be its own
 * deployable with its own database and the calls would cross the network.
 *
 * @module microservices/databaseperservice/database-per-service
 *
 * @author Animesh Kumar Dubey
 */

/** The customer service has no customer with that id. */
export class UnknownCustomerError extends Error {
  /** @param {string} customerId */
  constructor(customerId) {
    super(`unknown customer ${customerId}`);
    this.name = 'UnknownCustomerError';
  }
}

/** A reservation would take the customer over their credit limit. */
export class CreditLimitExceededError extends Error {
  /** @param {string} message */
  constructor(message) {
    super(message);
    this.name = 'CreditLimitExceededError';
  }
}

/** The order service has no order with that id. */
export class UnknownOrderError extends Error {
  /** @param {string} orderId */
  constructor(orderId) {
    super(`unknown order ${orderId}`);
    this.name = 'UnknownOrderError';
  }
}

/** Life cycle of an order. */
export const OrderStatus = Object.freeze({
  /** Credit is reserved. */
  PLACED: 'PLACED',
  /** Credit was released. */
  CANCELLED: 'CANCELLED',
});

/**
 * An order as the order service stores it (frozen).
 * @typedef {{orderId: string, customerId: string, amountCents: number, status: string}} Order
 */

/** Owns customers and their credit. Other services use only the methods below. */
export class CustomerService {
  /**
   * The customer service's database: a private field nobody else can reach.
   * customer id -> { creditLimitCents, reservations: Map<orderId, amount> }.
   * Reservations are keyed by order so each can be released exactly once.
   * @type {Map<string, {creditLimitCents: number, reservations: Map<string, number>}>}
   */
  #customers = new Map();

  /**
   * Adds a customer with a credit limit (0 is allowed).
   * @param {string} customerId
   * @param {number} creditLimitCents
   * @throws {RangeError} if the id is taken or the limit is negative
   */
  registerCustomer(customerId, creditLimitCents) {
    if (this.#customers.has(customerId)) throw new RangeError(`customer ${customerId} already exists`);
    if (creditLimitCents < 0) throw new RangeError('credit limit must not be negative');
    this.#customers.set(customerId, { creditLimitCents, reservations: new Map() });
  }

  /**
   * Credit limit minus everything currently reserved.
   * @param {string} customerId
   * @returns {number}
   * @throws {UnknownCustomerError}
   */
  availableCredit(customerId) {
    const row = this.#row(customerId);
    let reserved = 0;
    for (const amount of row.reservations.values()) reserved += amount;
    return row.creditLimitCents - reserved;
  }

  /**
   * Reserves credit for an order. Reserving exactly the available credit is allowed.
   * @param {string} customerId
   * @param {string} orderId
   * @param {number} amountCents
   * @throws {UnknownCustomerError} if the customer does not exist
   * @throws {RangeError} if the amount is not positive or the order already holds a reservation
   * @throws {CreditLimitExceededError} if the amount is more than the available credit
   */
  reserveCredit(customerId, orderId, amountCents) {
    const row = this.#row(customerId);
    if (amountCents <= 0) throw new RangeError('amount must be positive');
    if (row.reservations.has(orderId)) throw new RangeError(`order ${orderId} already holds a reservation`);
    const available = this.availableCredit(customerId);
    if (amountCents > available) {
      throw new CreditLimitExceededError(`customer ${customerId}: ${amountCents} requested, ${available} available`);
    }
    row.reservations.set(orderId, amountCents);
  }

  /**
   * Releases the reservation held by `orderId`. Idempotent on purpose: a
   * caller that retries after a timeout must not release credit twice.
   * @param {string} customerId
   * @param {string} orderId
   * @returns {boolean} whether there was a reservation
   * @throws {UnknownCustomerError}
   */
  releaseCredit(customerId, orderId) {
    return this.#row(customerId).reservations.delete(orderId);
  }

  #row(customerId) {
    const row = this.#customers.get(customerId);
    if (!row) throw new UnknownCustomerError(customerId);
    return row;
  }
}

/** Owns orders. Asks the customer service for credit through its public API. */
export class OrderService {
  #customers;
  /** @type {Map<string, Order>} the order service's own private store */
  #orders = new Map();

  /** @param {CustomerService} customers the only way to reach customer data */
  constructor(customers) {
    this.#customers = customers;
  }

  /**
   * Reserves credit for the order and stores it as PLACED.
   * @param {string} orderId
   * @param {string} customerId
   * @param {number} amountCents
   * @returns {Order}
   * @throws {RangeError} if the amount is not positive or the order id is already used
   * @throws {UnknownCustomerError | CreditLimitExceededError} from the customer service
   */
  placeOrder(orderId, customerId, amountCents) {
    if (amountCents <= 0) throw new RangeError('amount must be positive');
    if (this.#orders.has(orderId)) throw new RangeError(`order ${orderId} already exists`);
    // The credit rule lives in the customer service; we only ask. If this
    // throws, nothing has been written on our side.
    this.#customers.reserveCredit(customerId, orderId, amountCents);
    const order = Object.freeze({ orderId, customerId, amountCents, status: OrderStatus.PLACED });
    this.#orders.set(orderId, order);
    return order;
  }

  /**
   * Releases the order's credit and marks it CANCELLED.
   * @param {string} orderId
   * @throws {UnknownOrderError} if the order does not exist
   * @throws {Error} if the order is not PLACED
   */
  cancelOrder(orderId) {
    const order = this.#order(orderId);
    if (order.status !== OrderStatus.PLACED) throw new Error(`order ${orderId} is ${order.status}`);
    this.#customers.releaseCredit(order.customerId, orderId);
    this.#orders.set(orderId, Object.freeze({ ...order, status: OrderStatus.CANCELLED }));
  }

  /**
   * @param {string} orderId
   * @returns {string} "PLACED" or "CANCELLED"
   * @throws {UnknownOrderError}
   */
  orderStatus(orderId) {
    return this.#order(orderId).status;
  }

  /**
   * @param {string} orderId
   * @returns {Order | undefined}
   */
  getOrder(orderId) {
    return this.#orders.get(orderId);
  }

  #order(orderId) {
    const order = this.#orders.get(orderId);
    if (!order) throw new UnknownOrderError(orderId);
    return order;
  }
}

// ---------------------------------------------------------------------------
// Anti-pattern, kept for comparison: two services sharing one database.
// ---------------------------------------------------------------------------

/** One store for every service: the thing Database per Service avoids. */
export class SharedDatabase {
  constructor() {
    /**
     * Public on purpose: every service can read and write it.
     * @type {Map<string, {creditLimitCents: number, reservedCents: number}>}
     */
    this.customers = new Map();
    /** @type {Map<string, number>} order id -> amount */
    this.orders = new Map();
  }

  /**
   * Whether more credit is reserved than the limit allows (a broken invariant).
   * @param {string} customerId
   * @returns {boolean}
   */
  overCommitted(customerId) {
    const row = this.customers.get(customerId);
    return row.reservedCents > row.creditLimitCents;
  }
}

/**
 * DO NOT COPY: an order service that reads the customer table directly.
 *
 * It re-implements the credit rule from memory as "amount <= limit" and
 * forgets reservations that already exist, so two orders that each fit the
 * limit are both accepted and the shared table ends up over-committed.
 */
export class SharedDatabaseOrderService {
  #db;

  /** @param {SharedDatabase} db */
  constructor(db) {
    this.#db = db;
  }

  /**
   * Places an order by reading and writing the customer row directly.
   * @param {string} orderId
   * @param {string} customerId
   * @param {number} amountCents
   * @throws {CreditLimitExceededError} only if this single order exceeds the limit
   */
  placeOrder(orderId, customerId, amountCents) {
    const row = this.#db.customers.get(customerId);
    if (amountCents > row.creditLimitCents) {
      throw new CreditLimitExceededError(`${amountCents} exceeds the limit`); // the copied, outdated rule
    }
    row.reservedCents += amountCents; // a second writer to the customer's column
    this.#db.orders.set(orderId, amountCents);
  }
}

/**
 * Runnable demo: the order service never touches the customer service's
 * data; it asks `CustomerService` to reserve credit through its API. Shows
 * placing orders until the credit limit is reached, cancelling an order to
 * release its credit, and the errors for an unknown customer, a repeated
 * cancel and an unknown order. Ends with the shared-database anti-pattern,
 * where a copied rule lets the customer get over-committed.
 *
 * Run from `designpatterns/nodejs`:
 *
 *     node microservices/databaseperservice/database-per-service.js
 *
 * Importing this module (tests, other lessons) does not run it.
 */
function main() {
  console.log('== Database per Service: orders ask customers for credit ==');
  const customers = new CustomerService();
  customers.registerCustomer('c1', 10_000);
  const orders = new OrderService(customers);
  const o1 = orders.placeOrder('o1', 'c1', 6000);
  console.log(`placeOrder('o1', 'c1', 6000) -> ${o1.status}; available credit ${customers.availableCredit('c1')}`);
  try {
    orders.placeOrder('o2', 'c1', 6000);
  } catch (err) {
    // The check failed in the customer service, so the order service wrote nothing.
    console.log(`placeOrder('o2', 'c1', 6000) -> error: ${err.name}: ${err.message}; getOrder('o2') ${orders.getOrder('o2')}`);
  }
  orders.cancelOrder('o1');
  console.log(`cancelOrder('o1') -> status ${orders.orderStatus('o1')}; available credit ${customers.availableCredit('c1')}`);
  console.log(`placeOrder('o2', 'c1', 6000) -> ${orders.placeOrder('o2', 'c1', 6000).status}; available ${customers.availableCredit('c1')}`);
  const attempts = [
    ["placeOrder('o3', 'c9', 100)", () => orders.placeOrder('o3', 'c9', 100)],
    ["cancelOrder('o1') again", () => orders.cancelOrder('o1')],
    ["orderStatus('o7')", () => orders.orderStatus('o7')],
  ];
  for (const [label, attempt] of attempts) {
    try {
      attempt();
    } catch (err) {
      console.log(`${label} -> error: ${err.name}: ${err.message}`);
    }
  }

  // Anti-pattern: the order service writes the customer's columns directly
  // with a stale copy of the rule (it checks each order, not the total).
  const shared = new SharedDatabase();
  shared.customers.set('c1', { creditLimitCents: 10_000, reservedCents: 0 });
  const sharedOrders = new SharedDatabaseOrderService(shared);
  sharedOrders.placeOrder('o1', 'c1', 6000);
  sharedOrders.placeOrder('o2', 'c1', 6000);
  console.log(`shared database: two orders of 6000 against a 10000 limit -> overCommitted ${shared.overCommitted('c1')}`);
}

if (process.argv[1] === import.meta.filename) main();
