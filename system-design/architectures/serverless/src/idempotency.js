/**
 * At-least-once delivery means a handler must be idempotent. This module
 * has the pieces of the classic serverless double-charge bug and its fix:
 *
 * - `PaymentProvider`: a card processor that charges every call, unless the
 *   call carries an idempotency key it has seen before (the way payment
 *   APIs such as Stripe's accept an `Idempotency-Key`), in which case it
 *   returns the first charge again.
 * - `IdempotencyStore`: a key-value table with a strongly consistent
 *   conditional write (the "put if absent" that DynamoDB, Redis SET NX or a
 *   SQL unique key give). `begin` claims a key with an IN_PROGRESS record
 *   and a lease; `complete` stores the result; a later delivery of the
 *   same key gets the stored result. It also offers an eventually
 *   consistent read and an unconditional write, to show the anomaly they
 *   allow (two concurrent deliveries both read "absent" and both charge).
 * - `chargeOne`: the handler logic in four modes:
 *     naive        charge on every delivery;
 *     store        claim the order id in the store first (fixes duplicates
 *                  that arrive after the first finished, and concurrent ones);
 *     store+key    the store and the order id as the provider's idempotency
 *                  key (also fixes the delivery that timed out after
 *                  charging: its record stayed IN_PROGRESS, the lease ran
 *                  out, the retry charged again; with the key the provider
 *                  returns the first charge);
 *     eventual     check-then-act on an eventually consistent read.
 * - `refundOne`: the other direction, for a checkout that fails after the
 *   card was charged. It closes the order in the store first, so that no
 *   later delivery can charge it or be answered with the old charge, and
 *   then asks the provider to pay back, with an idempotency key of its own:
 *   however often the step is retried, the money goes back once.
 * @module idempotency
 *
 * @author Animesh Kumar Dubey
 */

import { RetryableError } from './platform.js';

/** The order was cancelled and its money paid back: it can never be charged again. Not worth retrying. */
export class PaymentClosed extends Error {
  constructor(orderId) {
    super(`order ${orderId} was cancelled; a new purchase needs a new order id`);
    this.name = 'PaymentClosed';
  }
}

/** The answer to a charge: what was charged, not what became of it later. */
const answer = ({ chargeId, orderId, amountCents }, replayed) => ({ chargeId, orderId, amountCents, replayed });

/** A card processor that honours idempotency keys. */
export class PaymentProvider {
  constructor() {
    this.charges = [];
    this.byKey = new Map();
    this.byOrder = new Map(); // order id -> its charges
    this.closed = new Set(); // cancelled orders
    this.stats = { calls: 0, charges: 0, keyReplays: 0, amountCents: 0, refunds: 0, refundedCents: 0 };
  }

  /**
   * @param {{orderId: string, amountCents: number, idempotencyKey?: string, checkoutId?: string|null}} req
   *   `checkoutId` is kept with the charge (payment APIs call this metadata): who may pay it back
   * @returns {{chargeId: string, orderId: string, amountCents: number, replayed: boolean}}
   */
  charge({ orderId, amountCents, idempotencyKey, checkoutId = null }) {
    this.stats.calls++;
    // Checked before the key: a replay of a refunded charge would look like a payment.
    if (this.closed.has(orderId)) throw new PaymentClosed(orderId);
    if (idempotencyKey && this.byKey.has(idempotencyKey)) {
      this.stats.keyReplays++;
      return answer(this.byKey.get(idempotencyKey), true);
    }
    const c = { chargeId: `ch_${String(this.charges.length + 1).padStart(6, '0')}`, orderId, amountCents, checkoutId, refunded: false };
    this.charges.push(c);
    this.stats.charges++;
    this.stats.amountCents += amountCents;
    this.byOrder.set(orderId, [...(this.byOrder.get(orderId) ?? []), c]);
    if (idempotencyKey) this.byKey.set(idempotencyKey, c);
    return answer(c, false);
  }

  /**
   * Pays back every charge one checkout made for an order. With `close` it
   * also refuses any later charge of that order, even one still on its way
   * from a delivery that everybody has given up on.
   * @param {{orderId: string, checkoutId: string|null, close: boolean, idempotencyKey: string}} req
   * @returns {{orderId: string, refundedCents: number, closed: boolean, replayed: boolean}} 0 cents if this checkout never charged the card
   */
  refund({ orderId, checkoutId, close, idempotencyKey }) {
    this.stats.calls++;
    if (this.byKey.has(idempotencyKey)) {
      this.stats.keyReplays++;
      return { ...this.byKey.get(idempotencyKey), replayed: true };
    }
    if (close) this.closed.add(orderId);
    let refundedCents = 0;
    for (const c of this.byOrder.get(orderId) ?? []) {
      if (c.refunded || c.checkoutId !== checkoutId) continue;
      c.refunded = true;
      refundedCents += c.amountCents;
      this.stats.refunds++;
    }
    this.stats.refundedCents += refundedCents;
    const r = { orderId, refundedCents, closed: close };
    this.byKey.set(idempotencyKey, r);
    return { ...r, replayed: false };
  }

  /** @param {string} orderId @param {string|null} checkoutId @returns {boolean} somebody else paid for the order, and that payment stands */
  paidElsewhere(orderId, checkoutId) {
    return (this.byOrder.get(orderId) ?? []).some((c) => !c.refunded && c.checkoutId !== checkoutId);
  }

  /** @param {string} orderId @returns {number} charges made for an order */
  chargesFor(orderId) {
    return this.byOrder.get(orderId)?.length ?? 0;
  }

  /** @param {string} orderId @returns {number} charges of an order that were paid back */
  refundsFor(orderId) {
    return (this.byOrder.get(orderId) ?? []).filter((c) => c.refunded).length;
  }

  /** @returns {{orders: number, doubleCharged: number, extraCharges: number}} */
  summary() {
    let doubleCharged = 0;
    let extra = 0;
    for (const { length: n } of this.byOrder.values()) {
      if (n > 1) {
        doubleCharged++;
        extra += n - 1;
      }
    }
    return { orders: this.byOrder.size, doubleCharged, extraCharges: extra };
  }
}

/** An idempotency table. */
export class IdempotencyStore {
  /**
   * @param {object} o
   * @param {{now(): number}} o.clock
   * @param {number} [o.leaseMs] how long an IN_PROGRESS claim blocks other deliveries
   * @param {number} [o.ttlMs] how long a COMPLETED result is kept (longer than any redelivery)
   * @param {number} [o.replicaLagMs] staleness of `readEventual`
   */
  constructor({ clock, leaseMs = 10_000, ttlMs = 24 * 3_600_000, replicaLagMs = 0 }) {
    Object.assign(this, { clock, leaseMs, ttlMs, replicaLagMs });
    this.records = new Map();
    this.history = new Map(); // key -> [{at, record}] for the eventually consistent read
    this.stats = { begun: 0, hits: 0, inProgress: 0, leaseTakeovers: 0, completed: 0 };
  }

  #write(key, record) {
    this.records.set(key, record);
    let h = this.history.get(key);
    if (!h) this.history.set(key, (h = []));
    h.push({ at: this.clock.now(), record });
  }

  /**
   * Conditional write: claims `key` if it is absent, or if an earlier claim's
   * lease or a result's TTL has run out. A closed order is never claimed.
   * @param {string} key
   * @param {string} owner the request id claiming it
   * @returns {{status: 'started'|'in_progress'|'completed'|'closed', result?: object}}
   */
  begin(key, owner) {
    const now = this.clock.now();
    const r = this.records.get(key);
    if (r?.status === 'CLOSED' && now < r.expiresAt) return { status: 'closed' };
    if (r?.status === 'COMPLETED' && now < r.expiresAt) {
      this.stats.hits++;
      return { status: 'completed', result: r.result };
    }
    if (r?.status === 'IN_PROGRESS' && now < r.expiresAt) {
      this.stats.inProgress++;
      return { status: 'in_progress' };
    }
    if (r?.status === 'IN_PROGRESS') this.stats.leaseTakeovers++;
    this.stats.begun++;
    this.#write(key, { status: 'IN_PROGRESS', owner, expiresAt: now + this.leaseMs });
    return { status: 'started' };
  }

  /** Stores the result for `key`, unless the key was closed while the work ran. */
  complete(key, owner, result) {
    if (this.records.get(key)?.status === 'CLOSED') return;
    this.stats.completed++;
    this.#write(key, { status: 'COMPLETED', owner, result, expiresAt: this.clock.now() + this.ttlMs });
  }

  /** Closes `key` for good, whatever its record says now: a cancelled order cannot be claimed, completed or replayed. */
  close(key, owner) {
    this.#write(key, { status: 'CLOSED', owner, expiresAt: this.clock.now() + this.ttlMs });
  }

  /** Drops a claim after a handled failure, so the retry can start at once. */
  release(key, owner) {
    const r = this.records.get(key);
    if (r?.status === 'IN_PROGRESS' && r.owner === owner) this.records.delete(key);
  }

  /** An eventually consistent read: the record as it was `replicaLagMs` ago. */
  readEventual(key) {
    const h = this.history.get(key);
    if (!h) return null;
    const cut = this.clock.now() - this.replicaLagMs;
    for (let i = h.length - 1; i >= 0; i--) if (h[i].at <= cut) return h[i].record;
    return null;
  }

  /** An unconditional write (no check that the key is still free). */
  put(key, record) {
    this.#write(key, record);
  }
}

/** The charge modes, from the bug to the fix. */
export const CHARGE_MODES = Object.freeze(['naive', 'eventual', 'store', 'store+key']);

/**
 * Charges one order. Runs inside a handler: the provider call is made now
 * and the result is recorded when the handler phase completes (`ctx.defer`),
 * as code after an `await` would. A delivery that times out never records.
 * @param {{orderId: string, amountCents: number, checkoutId?: string|null}} order
 * @param {object} ctx the handler context
 * @param {{store: IdempotencyStore, provider: PaymentProvider, mode: string}} deps
 * @returns {object} the charge (or the stored one)
 */
export function chargeOne(order, ctx, { store, provider, mode }) {
  const { orderId, amountCents, checkoutId = null } = order;
  if (typeof orderId !== 'string' || !Number.isInteger(amountCents) || amountCents <= 0) throw new TypeError('order needs orderId and a positive amountCents');
  if (mode === 'naive') return provider.charge({ orderId, amountCents, checkoutId });
  if (mode === 'eventual') {
    const seen = store.readEventual(orderId);
    if (seen?.status === 'CLOSED') throw new PaymentClosed(orderId);
    if (seen?.status === 'COMPLETED') return { ...seen.result, replayed: true };
    const c = provider.charge({ orderId, amountCents, checkoutId });
    ctx.defer(() => store.put(orderId, { status: 'COMPLETED', result: c, expiresAt: Infinity }));
    return c;
  }
  const claim = store.begin(orderId, ctx.requestId);
  if (claim.status === 'closed') throw new PaymentClosed(orderId);
  if (claim.status === 'completed') return { ...claim.result, replayed: true };
  if (claim.status === 'in_progress') throw new RetryableError(`order ${orderId} is being charged by another delivery`);
  const c = provider.charge({ orderId, amountCents, checkoutId, ...(mode === 'store+key' ? { idempotencyKey: `charge:${orderId}` } : {}) });
  ctx.defer(() => store.complete(orderId, ctx.requestId, c));
  return c;
}

/**
 * Pays back what a failed checkout charged. Safe to run any number of times,
 * and when the card was never charged. The order of the two writes matters:
 * with the provider first, a crash in between would leave a store that still
 * answers "paid" for money that has gone back.
 * @param {{orderId: string, checkoutId: string|null}} order
 * @param {object} ctx the handler context
 * @param {{store: IdempotencyStore, provider: PaymentProvider}} deps
 * @returns {{orderId: string, refundedCents: number, closed: boolean, replayed: boolean}}
 */
export function refundOne({ orderId, checkoutId = null }, ctx, { store, provider }) {
  if (typeof orderId !== 'string') throw new TypeError('a refund needs an orderId');
  // The same order id may also have been paid through the payments queue, or by an earlier checkout.
  // That payment is not ours to take back, and its order is not ours to close.
  const close = !provider.paidElsewhere(orderId, checkoutId);
  if (close) store.close(orderId, ctx.requestId);
  return provider.refund({ orderId, checkoutId, close, idempotencyKey: `refund:${orderId}:${checkoutId}` });
}

/**
 * A handler for one order (sync or async invocation).
 * @param {{store: IdempotencyStore, provider: PaymentProvider, mode: string}} deps
 */
export const chargeHandler = (deps) => (event, ctx) => chargeOne(event, ctx, deps);

/**
 * A handler for a queue batch: charges each record, and reports the ones
 * that must be retried (in progress elsewhere) as partial batch failures. A
 * record of a cancelled order is done, not failed: an error here would send
 * the whole batch round again, and its good neighbours to the DLQ with it.
 * @param {{store: IdempotencyStore, provider: PaymentProvider, mode: string}} deps
 */
export const chargeBatchHandler = (deps) => (event, ctx) => {
  const batchItemFailures = [];
  const charged = [];
  const closed = [];
  for (const r of event.Records) {
    try {
      charged.push(chargeOne(r.body, ctx, deps).chargeId);
    } catch (err) {
      if (err instanceof RetryableError) batchItemFailures.push({ itemIdentifier: r.messageId });
      else if (err instanceof PaymentClosed) closed.push(r.body.orderId);
      else throw err;
    }
  }
  return { charged, closed, batchItemFailures };
};
